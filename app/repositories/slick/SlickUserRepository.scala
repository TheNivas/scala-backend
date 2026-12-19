package com.platform.repositories.slick

import com.platform.domain.security.Role
import com.platform.domain.users.User
import com.platform.repositories.contracts.{
  RefreshRotationResult,
  RefreshTokenRecord,
  UserRepository
}
import com.platform.repositories.slick.tables.PlatformSlickTables
import play.api.db.slick.{DatabaseConfigProvider, HasDatabaseConfigProvider}
import slick.jdbc.{GetResult, JdbcProfile}

import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class SlickUserRepository @Inject() (
    protected val dbConfigProvider: DatabaseConfigProvider
)(implicit ec: ExecutionContext)
    extends UserRepository
    with HasDatabaseConfigProvider[JdbcProfile]
    with PlatformSlickTables {

  import profile.api._

  implicit private val getRefreshTokenResult: GetResult[RefreshTokenRecord] = GetResult { r =>
    RefreshTokenRecord(
      id = UUID.fromString(r.nextString()),
      userId = UUID.fromString(r.nextString()),
      familyId = UUID.fromString(r.nextString()),
      tokenHash = r.nextString(),
      expiresAt = r.nextTimestamp().toInstant,
      revokedAt = r.nextTimestampOption().map(_.toInstant),
      replacedBy = r.nextStringOption().map(UUID.fromString)
    )
  }

  // --- Lifted Embedding CRUD & Type-Safe Joins ---

  override def createUser(email: String, passwordHash: String): Future[Either[String, User]] = {
    val now = Instant.now()
    val user = User(
      id = UUID.randomUUID(),
      email = email.trim.toLowerCase,
      passwordHash = Some(passwordHash),
      oidcIssuer = None,
      oidcSubject = None,
      emailVerified = false,
      isActive = true,
      createdAt = now,
      updatedAt = now
    )

    val action = for {
      _           <- usersTable += user
      userRoleOpt <- rolesTable.filter(_.name === Role.User.name).map(_.id).result.headOption
      _ <- userRoleOpt match {
        case Some(roleId) => userRolesTable += UserRoleRow(user.id, roleId, now)
        case None         => DBIO.successful(0)
      }
    } yield Right(user)

    db.run(action.transactionally).recover {
      case ex: SQLException if ex.getSQLState == "23505" => Left("Email already registered")
    }
  }

  override def findByEmail(email: String): Future[Option[User]] =
    db.run(usersTable.filter(_.email === email.trim.toLowerCase).result.headOption)

  override def findById(userId: UUID): Future[Option[User]] =
    db.run(usersTable.filter(_.id === userId).result.headOption)

  /** Fetches user roles via a single Lifted Embedding join and resolves privileges in memory from
    * the static Role -> Privilege catalog (zero joins on permissions tables).
    */
  override def getRolesAndPermissions(userId: UUID): Future[(Set[String], Set[String])] = {
    val rolesQ = (for {
      ur <- userRolesTable if ur.userId === userId
      r  <- rolesTable if r.id === ur.roleId
    } yield r.name).result

    db.run(rolesQ).map { roleSeq =>
      val roles = roleSeq.toSet
      (roles, Role.privilegeCodesFor(roles))
    }
  }

  override def storeRefreshToken(
      userId: UUID,
      familyId: UUID,
      tokenHash: String,
      expiresAt: Instant
  ): Future[UUID] = {
    val id = UUID.randomUUID()
    val record = RefreshTokenRecord(
      id,
      userId,
      familyId,
      tokenHash,
      expiresAt,
      revokedAt = None,
      replacedBy = None
    )
    db.run(refreshTokensTable += record).map(_ => id)
  }

  override def revokeRefreshTokenFamily(familyId: UUID): Future[Int] = {
    val q = refreshTokensTable
      .filter(t => t.familyId === familyId && t.revokedAt.isEmpty)
      .map(_.revokedAt)
      .update(Some(Instant.now()))
    db.run(q)
  }

  override def revokeAllRefreshTokensForUser(userId: UUID): Future[Int] = {
    val q = refreshTokensTable
      .filter(t => t.userId === userId && t.revokedAt.isEmpty)
      .map(_.revokedAt)
      .update(Some(Instant.now()))
    db.run(q)
  }

  override def listRoles(): Future[Seq[String]] =
    Future.successful(Role.all.map(_.name))

  // --- PostgreSQL-Native Plain SQL (FOR UPDATE row lock & JSONB audit) ---

  /** Transactional refresh token rotation with reuse detection. Uses Plain SQL `SELECT ... FOR
    * UPDATE` to serialize concurrent refresh attempts on the same token. Crucially, when reuse is
    * detected, family revocation is COMMITTED (not rolled back).
    */
  override def rotateRefreshToken(
      oldTokenHash: String,
      newTokenHash: String,
      newExpiresAt: Instant
  ): Future[RefreshRotationResult] = {
    val tx = for {
      tokenOpt <- sql"""
        SELECT id::text, user_id::text, family_id::text, token_hash, expires_at, revoked_at, replaced_by::text
        FROM refresh_tokens
        WHERE token_hash = $oldTokenHash
        FOR UPDATE
      """.as[RefreshTokenRecord].headOption

      result <- tokenOpt match {
        case None =>
          DBIO.successful(RefreshRotationResult.InvalidOrExpired)

        case Some(tok) if tok.revokedAt.isDefined || tok.replacedBy.isDefined =>
          // REUSE DETECTED: Revoke entire token family via Lifted Embedding and COMMIT
          refreshTokensTable
            .filter(t => t.familyId === tok.familyId && t.revokedAt.isEmpty)
            .map(_.revokedAt)
            .update(Some(Instant.now()))
            .map(_ => RefreshRotationResult.TokenReuseDetected)

        case Some(tok) if tok.expiresAt.isBefore(Instant.now()) =>
          DBIO.successful(RefreshRotationResult.InvalidOrExpired)

        case Some(tok) =>
          val newId = UUID.randomUUID()
          val newRecord = RefreshTokenRecord(
            newId,
            tok.userId,
            tok.familyId,
            newTokenHash,
            newExpiresAt,
            None,
            None
          )
          for {
            _ <- refreshTokensTable += newRecord
            _ <- refreshTokensTable
              .filter(_.id === tok.id)
              .map(t => (t.revokedAt, t.replacedBy))
              .update((Some(Instant.now()), Some(newId)))
            userOpt <- usersTable
              .filter(u => u.id === tok.userId && u.isActive === true)
              .result
              .headOption
            res <- userOpt match {
              case None => DBIO.successful(RefreshRotationResult.InvalidOrExpired)
              case Some(user) =>
                val rolesQ = (for {
                  ur <- userRolesTable if ur.userId === user.id
                  r  <- rolesTable if r.id === ur.roleId
                } yield r.name).result
                rolesQ.map { rs =>
                  val roles = rs.toSet
                  RefreshRotationResult.Rotated(
                    user,
                    roles,
                    Role.privilegeCodesFor(roles),
                    tok.familyId
                  )
                }
            }
          } yield res
      }
    } yield result

    db.run(tx.transactionally)
  }

  override def assignRole(actorId: UUID, targetUserId: UUID, roleName: String): Future[Boolean] = {
    val tx = for {
      inserted <- sqlu"""
        INSERT INTO user_roles (user_id, role_id)
        SELECT ${targetUserId.toString}::uuid, id FROM roles WHERE name = $roleName
        ON CONFLICT DO NOTHING
      """
      _ <- sqlu"""
        INSERT INTO audit_logs (actor_id, action, target_type, target_id, metadata)
        VALUES (${actorId.toString}::uuid, 'ROLE_ASSIGNED', 'user', ${targetUserId.toString}, jsonb_build_object('role', $roleName))
      """
    } yield inserted >= 0
    db.run(tx.transactionally)
  }

  override def revokeRole(actorId: UUID, targetUserId: UUID, roleName: String): Future[Boolean] = {
    val tx = for {
      deleted <- sqlu"""
        DELETE FROM user_roles
        WHERE user_id = ${targetUserId.toString}::uuid
          AND role_id = (SELECT id FROM roles WHERE name = $roleName)
      """
      _ <- sqlu"""
        INSERT INTO audit_logs (actor_id, action, target_type, target_id, metadata)
        VALUES (${actorId.toString}::uuid, 'ROLE_REVOKED', 'user', ${targetUserId.toString}, jsonb_build_object('role', $roleName))
      """
    } yield deleted > 0
    db.run(tx.transactionally)
  }
}
