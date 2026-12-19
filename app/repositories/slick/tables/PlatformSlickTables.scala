package com.platform.repositories.slick.tables

import com.platform.domain.jobs.{JobErrorRecord, JobStatus}
import com.platform.domain.uploads.{FileUploadRecord, UploadMode, UploadPartRecord, UploadStatus}
import com.platform.domain.users.User
import com.platform.repositories.contracts.RefreshTokenRecord
import slick.jdbc.JdbcProfile
import slick.lifted.{ForeignKeyQuery, PrimaryKey, ProvenShape}

import java.time.Instant
import java.util.UUID

/** Type-safe Slick Lifted Embedding table definitions (`Table[T]` / `TableQuery[T]`).
  *
  * Strategy:
  *   - Use Lifted Embedding for standard CRUD, type-safe joins, sorting, pagination, and batch
  *     inserts.
  *   - Use Slick Plain SQL (`sql"""..."""`) only for PostgreSQL-specific clauses not expressible in
  *     Lifted Embedding (`FOR UPDATE SKIP LOCKED`, `ON CONFLICT DO NOTHING`, `jsonb_build_object`).
  */
trait PlatformSlickTables {
  protected val profile: JdbcProfile
  import profile.api._

  // Custom ADT <-> VARCHAR mappers (UUID and Instant are natively supported by Slick JdbcProfile)
  implicit val jobStatusColumnType: BaseColumnType[JobStatus] =
    MappedColumnType.base[JobStatus, String](
      _.wireValue,
      raw => JobStatus.fromString(raw).getOrElse(JobStatus.Failed)
    )

  implicit val uploadModeColumnType: BaseColumnType[UploadMode] =
    MappedColumnType.base[UploadMode, String](
      _.wireValue,
      raw => UploadMode.fromString(raw).getOrElse(UploadMode.PresignedSingle)
    )

  implicit val uploadStatusColumnType: BaseColumnType[UploadStatus] =
    MappedColumnType.base[UploadStatus, String](
      _.wireValue,
      raw => UploadStatus.fromString(raw).getOrElse(UploadStatus.Failed)
    )

  // --- Users & RBAC Tables ---

  final case class RoleRow(id: UUID, name: String, description: String)
  final case class PermissionRow(id: UUID, name: String, description: String)
  final case class UserRoleRow(userId: UUID, roleId: UUID, assignedAt: Instant)
  final case class RolePermissionRow(roleId: UUID, permissionId: UUID)

  class UsersTable(tag: Tag) extends Table[User](tag, "users") {
    def id            = column[UUID]("id", O.PrimaryKey)
    def email         = column[String]("email", O.Unique)
    def passwordHash  = column[Option[String]]("password_hash")
    def oidcIssuer    = column[Option[String]]("oidc_issuer")
    def oidcSubject   = column[Option[String]]("oidc_subject")
    def emailVerified = column[Boolean]("email_verified")
    def isActive      = column[Boolean]("is_active")
    def createdAt     = column[Instant]("created_at")
    def updatedAt     = column[Instant]("updated_at")

    override def * : ProvenShape[User] =
      (
        id,
        email,
        passwordHash,
        oidcIssuer,
        oidcSubject,
        emailVerified,
        isActive,
        createdAt,
        updatedAt
      )
        .mapTo[User]
  }

  class RolesTable(tag: Tag) extends Table[RoleRow](tag, "roles") {
    def id          = column[UUID]("id", O.PrimaryKey)
    def name        = column[String]("name", O.Unique)
    def description = column[String]("description")

    override def * : ProvenShape[RoleRow] = (id, name, description).mapTo[RoleRow]
  }

  class PermissionsTable(tag: Tag) extends Table[PermissionRow](tag, "permissions") {
    def id          = column[UUID]("id", O.PrimaryKey)
    def name        = column[String]("name", O.Unique)
    def description = column[String]("description")

    override def * : ProvenShape[PermissionRow] = (id, name, description).mapTo[PermissionRow]
  }

  class UserRolesTable(tag: Tag) extends Table[UserRoleRow](tag, "user_roles") {
    def userId     = column[UUID]("user_id")
    def roleId     = column[UUID]("role_id")
    def assignedAt = column[Instant]("assigned_at")

    def pk: PrimaryKey = primaryKey("pk_user_roles", (userId, roleId))
    def userFk: ForeignKeyQuery[UsersTable, User] =
      foreignKey("fk_user_roles_user", userId, usersTable)(
        _.id,
        onDelete = ForeignKeyAction.Cascade
      )
    def roleFk: ForeignKeyQuery[RolesTable, RoleRow] =
      foreignKey("fk_user_roles_role", roleId, rolesTable)(
        _.id,
        onDelete = ForeignKeyAction.Cascade
      )

    override def * : ProvenShape[UserRoleRow] = (userId, roleId, assignedAt).mapTo[UserRoleRow]
  }

  class RolePermissionsTable(tag: Tag) extends Table[RolePermissionRow](tag, "role_permissions") {
    def roleId       = column[UUID]("role_id")
    def permissionId = column[UUID]("permission_id")

    def pk: PrimaryKey = primaryKey("pk_role_permissions", (roleId, permissionId))

    override def * : ProvenShape[RolePermissionRow] =
      (roleId, permissionId).mapTo[RolePermissionRow]
  }

  class RefreshTokensTable(tag: Tag) extends Table[RefreshTokenRecord](tag, "refresh_tokens") {
    def id         = column[UUID]("id", O.PrimaryKey)
    def userId     = column[UUID]("user_id")
    def familyId   = column[UUID]("family_id")
    def tokenHash  = column[String]("token_hash", O.Unique)
    def expiresAt  = column[Instant]("expires_at")
    def revokedAt  = column[Option[Instant]]("revoked_at")
    def replacedBy = column[Option[UUID]]("replaced_by")

    override def * : ProvenShape[RefreshTokenRecord] =
      (id, userId, familyId, tokenHash, expiresAt, revokedAt, replacedBy).mapTo[RefreshTokenRecord]
  }

  // --- File Uploads & Multipart Parts Tables ---

  class FileUploadsTable(tag: Tag) extends Table[FileUploadRecord](tag, "file_uploads") {
    def id                = column[UUID]("id", O.PrimaryKey)
    def ownerId           = column[UUID]("owner_id")
    def storageProvider   = column[String]("storage_provider")
    def uploadMode        = column[UploadMode]("upload_mode")
    def storageKey        = column[String]("storage_key", O.Unique)
    def externalUploadId  = column[Option[String]]("external_upload_id")
    def originalFilename  = column[String]("original_filename")
    def contentType       = column[String]("content_type")
    def expectedSizeBytes = column[Long]("expected_size_bytes")
    def actualSizeBytes   = column[Option[Long]]("actual_size_bytes")
    def sha256Checksum    = column[Option[String]]("sha256_checksum")
    def etag              = column[Option[String]]("etag")
    def status            = column[UploadStatus]("status")
    def expiresAt         = column[Instant]("expires_at")
    def createdAt         = column[Instant]("created_at")
    def updatedAt         = column[Instant]("updated_at")

    override def * : ProvenShape[FileUploadRecord] =
      (
        id,
        ownerId,
        storageProvider,
        uploadMode,
        storageKey,
        externalUploadId,
        originalFilename,
        contentType,
        expectedSizeBytes,
        actualSizeBytes,
        sha256Checksum,
        etag,
        status,
        expiresAt,
        createdAt,
        updatedAt
      ).mapTo[FileUploadRecord]
  }

  class FileUploadPartsTable(tag: Tag) extends Table[UploadPartRecord](tag, "file_upload_parts") {
    def uploadId       = column[UUID]("upload_id")
    def partNumber     = column[Int]("part_number")
    def etag           = column[String]("etag")
    def sizeBytes      = column[Long]("size_bytes")
    def sha256Checksum = column[Option[String]]("sha256_checksum")

    def pk: PrimaryKey = primaryKey("pk_file_upload_parts", (uploadId, partNumber))

    override def * : ProvenShape[UploadPartRecord] =
      (uploadId, partNumber, etag, sizeBytes, sha256Checksum).mapTo[UploadPartRecord]
  }

  // --- Job Errors Table ---

  class JobErrorsTable(tag: Tag) extends Table[JobErrorRecord](tag, "job_errors") {
    def id           = column[UUID]("id", O.PrimaryKey)
    def jobId        = column[UUID]("job_id")
    def recordIndex  = column[Long]("record_index")
    def errorCode    = column[String]("error_code")
    def errorMessage = column[String]("error_message")
    def createdAt    = column[Instant]("created_at")

    override def * : ProvenShape[JobErrorRecord] =
      (id, jobId, recordIndex, errorCode, errorMessage, createdAt).mapTo[JobErrorRecord]
  }

  // TableQuery entry points
  val usersTable           = TableQuery[UsersTable]
  val rolesTable           = TableQuery[RolesTable]
  val permissionsTable     = TableQuery[PermissionsTable]
  val userRolesTable       = TableQuery[UserRolesTable]
  val rolePermissionsTable = TableQuery[RolePermissionsTable]
  val refreshTokensTable   = TableQuery[RefreshTokensTable]
  val fileUploadsTable     = TableQuery[FileUploadsTable]
  val fileUploadPartsTable = TableQuery[FileUploadPartsTable]
  val jobErrorsTable       = TableQuery[JobErrorsTable]
}
