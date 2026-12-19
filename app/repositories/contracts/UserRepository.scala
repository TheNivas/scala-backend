package com.platform.repositories.contracts

import com.platform.domain.users.User

import java.time.Instant
import java.util.UUID
import scala.concurrent.Future

final case class RefreshTokenRecord(
    id: UUID,
    userId: UUID,
    familyId: UUID,
    tokenHash: String,
    expiresAt: Instant,
    revokedAt: Option[Instant],
    replacedBy: Option[UUID]
)

sealed trait RefreshRotationResult
object RefreshRotationResult {
  final case class Rotated(
      user: User,
      roles: Set[String],
      permissions: Set[String],
      newFamilyId: UUID
  ) extends RefreshRotationResult
  case object TokenReuseDetected extends RefreshRotationResult
  case object InvalidOrExpired   extends RefreshRotationResult
}

trait UserRepository {
  def createUser(email: String, passwordHash: String): Future[Either[String, User]]
  def findByEmail(email: String): Future[Option[User]]
  def findById(userId: UUID): Future[Option[User]]
  def getRolesAndPermissions(userId: UUID): Future[(Set[String], Set[String])]
  def storeRefreshToken(
      userId: UUID,
      familyId: UUID,
      tokenHash: String,
      expiresAt: Instant
  ): Future[UUID]
  def rotateRefreshToken(
      oldTokenHash: String,
      newTokenHash: String,
      newExpiresAt: Instant
  ): Future[RefreshRotationResult]
  def revokeRefreshTokenFamily(familyId: UUID): Future[Int]
  def revokeAllRefreshTokensForUser(userId: UUID): Future[Int]
  def listRoles(): Future[Seq[String]]
  def assignRole(actorId: UUID, targetUserId: UUID, roleName: String): Future[Boolean]
  def revokeRole(actorId: UUID, targetUserId: UUID, roleName: String): Future[Boolean]
}
