package com.platform.api.dto

import com.platform.domain.jobs.{BackgroundJob, JobErrorRecord}
import com.platform.domain.uploads.{
  CompletedPartInput,
  FileUploadRecord,
  PresignedPartTicket,
  PresignedUploadTicket,
  UploadMode
}
import play.api.libs.json.{Format, Json, Reads, Writes}

// --- Health DTOs ---
final case class HealthResponse(status: String)
object HealthResponse { implicit val writes: Writes[HealthResponse] = Json.writes[HealthResponse] }

final case class ReadinessResponse(status: String, database: String, redis: String)
object ReadinessResponse {
  implicit val writes: Writes[ReadinessResponse] = Json.writes[ReadinessResponse]
}

// --- Auth & RBAC DTOs ---
final case class RegisterRequest(email: String, password: String)
object RegisterRequest { implicit val reads: Reads[RegisterRequest] = Json.reads[RegisterRequest] }

final case class RegisterResponse(userId: String, email: String)
object RegisterResponse {
  implicit val writes: Writes[RegisterResponse] = Json.writes[RegisterResponse]
}

final case class LoginRequest(email: String, password: String)
object LoginRequest { implicit val reads: Reads[LoginRequest] = Json.reads[LoginRequest] }

final case class RefreshRequest(refreshToken: String)
object RefreshRequest { implicit val reads: Reads[RefreshRequest] = Json.reads[RefreshRequest] }

final case class TokenResponse(
    tokenType: String,
    accessToken: String,
    refreshToken: String,
    expiresIn: Long
)
object TokenResponse { implicit val writes: Writes[TokenResponse] = Json.writes[TokenResponse] }

final case class SessionResponse(
    sessionId: String,
    clientIp: String,
    userAgent: String,
    createdAt: String,
    lastSeenAt: String,
    current: Boolean
)
object SessionResponse {
  implicit val writes: Writes[SessionResponse] = Json.writes[SessionResponse]
}

final case class SessionsListResponse(sessions: Seq[SessionResponse])
object SessionsListResponse {
  implicit val writes: Writes[SessionsListResponse] = Json.writes[SessionsListResponse]
}

final case class PrincipalResponse(
    userId: String,
    email: String,
    roles: Set[String],
    permissions: Set[String]
)
object PrincipalResponse {
  implicit val writes: Writes[PrincipalResponse] = Json.writes[PrincipalResponse]
}

final case class OidcStatusResponse(status: String)
object OidcStatusResponse {
  implicit val writes: Writes[OidcStatusResponse] = Json.writes[OidcStatusResponse]
}

final case class OidcMeResponse(authMethod: String)
object OidcMeResponse { implicit val writes: Writes[OidcMeResponse] = Json.writes[OidcMeResponse] }

final case class RolesListResponse(roles: Seq[String])
object RolesListResponse {
  implicit val writes: Writes[RolesListResponse] = Json.writes[RolesListResponse]
}

final case class AssignRoleRequest(roleName: String)
object AssignRoleRequest {
  implicit val reads: Reads[AssignRoleRequest] = Json.reads[AssignRoleRequest]
}

final case class AssignRoleResponse(userId: String, roleName: String, status: String)
object AssignRoleResponse {
  implicit val writes: Writes[AssignRoleResponse] = Json.writes[AssignRoleResponse]
}

// --- Background Job DTOs ---
final case class SubmitJobRequest(
    jobType: String,
    inputReference: String,
    idempotencyKey: Option[String],
    totalRecords: Option[Long]
)
object SubmitJobRequest {
  implicit val reads: Reads[SubmitJobRequest] = Json.reads[SubmitJobRequest]
}

final case class JobAcceptedResponse(jobId: String, status: String, statusUrl: String)
object JobAcceptedResponse {
  implicit val writes: Writes[JobAcceptedResponse] = Json.writes[JobAcceptedResponse]
}

final case class JobStatusActionResponse(jobId: String, status: String)
object JobStatusActionResponse {
  implicit val writes: Writes[JobStatusActionResponse] = Json.writes[JobStatusActionResponse]
}

final case class JobResponse(
    jobId: String,
    ownerId: String,
    jobType: String,
    status: String,
    totalRecords: Option[Long],
    processedRecords: Long,
    successfulRecords: Long,
    failedRecords: Long,
    attemptCount: Int,
    maxAttempts: Int,
    errorSummary: Option[String],
    createdAt: String,
    updatedAt: String
)
object JobResponse {
  implicit val writes: Writes[JobResponse] = Json.writes[JobResponse]
  def fromDomain(j: BackgroundJob): JobResponse = JobResponse(
    jobId = j.id.toString,
    ownerId = j.ownerId.toString,
    jobType = j.jobType,
    status = j.status.wireValue,
    totalRecords = j.totalRecords,
    processedRecords = j.processedRecords,
    successfulRecords = j.successfulRecords,
    failedRecords = j.failedRecords,
    attemptCount = j.attemptCount,
    maxAttempts = j.maxAttempts,
    errorSummary = j.errorSummary,
    createdAt = j.createdAt.toString,
    updatedAt = j.updatedAt.toString
  )
}

final case class JobListResponse(items: Seq[JobResponse])
object JobListResponse {
  implicit val writes: Writes[JobListResponse] = Json.writes[JobListResponse]
}

final case class JobProgressResponse(
    jobId: String,
    status: String,
    totalRecords: Option[Long],
    processedRecords: Long,
    successfulRecords: Long,
    failedRecords: Long,
    percentComplete: Option[Double]
)
object JobProgressResponse {
  implicit val writes: Writes[JobProgressResponse] = Json.writes[JobProgressResponse]
}

final case class JobErrorResponse(
    id: String,
    recordIndex: Long,
    errorCode: String,
    errorMessage: String,
    createdAt: String
)
object JobErrorResponse {
  implicit val writes: Writes[JobErrorResponse] = Json.writes[JobErrorResponse]
  def fromDomain(e: JobErrorRecord): JobErrorResponse =
    JobErrorResponse(
      e.id.toString,
      e.recordIndex,
      e.errorCode,
      e.errorMessage,
      e.createdAt.toString
    )
}

final case class JobErrorListResponse(items: Seq[JobErrorResponse])
object JobErrorListResponse {
  implicit val writes: Writes[JobErrorListResponse] = Json.writes[JobErrorListResponse]
}

// --- File Upload DTOs ---
final case class PresignUploadRequest(filename: String, contentType: String, sizeBytes: Long)
object PresignUploadRequest {
  implicit val reads: Reads[PresignUploadRequest] = Json.reads[PresignUploadRequest]
}

final case class PresignUploadResponse(
    uploadId: String,
    uploadMode: String,
    storageProvider: String,
    uploadUrl: String,
    httpMethod: String,
    requiredHeaders: Map[String, String],
    maxBytes: Long,
    expiresAt: String
)
object PresignUploadResponse {
  implicit val writes: Writes[PresignUploadResponse] = Json.writes[PresignUploadResponse]
  def fromTicket(t: PresignedUploadTicket): PresignUploadResponse = PresignUploadResponse(
    uploadId = t.uploadId.toString,
    uploadMode = UploadMode.PresignedSingle.wireValue,
    storageProvider = t.storageProvider,
    uploadUrl = t.uploadUrl,
    httpMethod = t.httpMethod,
    requiredHeaders = t.requiredHeaders,
    maxBytes = t.maxBytes,
    expiresAt = t.expiresAt.toString
  )
}

final case class UploadedContentResponse(
    uploadId: String,
    status: String,
    actualSizeBytes: Long,
    sha256Checksum: String,
    etag: String
)
object UploadedContentResponse {
  implicit val writes: Writes[UploadedContentResponse] = Json.writes[UploadedContentResponse]
}

final case class CompleteUploadRequest(expectedSha256: Option[String])
object CompleteUploadRequest {
  implicit val reads: Reads[CompleteUploadRequest] = Json.reads[CompleteUploadRequest]
}

final case class UploadReadyResponse(
    uploadId: String,
    uploadMode: String,
    status: String,
    storageProvider: String,
    storageKey: String,
    actualSizeBytes: Option[Long],
    sha256Checksum: Option[String],
    etag: Option[String]
)
object UploadReadyResponse {
  implicit val writes: Writes[UploadReadyResponse] = Json.writes[UploadReadyResponse]
}

final case class InitiateMultipartRequest(
    filename: String,
    contentType: String,
    totalSizeBytes: Long
)
object InitiateMultipartRequest {
  implicit val reads: Reads[InitiateMultipartRequest] = Json.reads[InitiateMultipartRequest]
}

final case class InitiateMultipartResponse(
    uploadId: String,
    uploadMode: String,
    storageProvider: String,
    storageKey: String,
    externalUploadId: String,
    status: String
)
object InitiateMultipartResponse {
  implicit val writes: Writes[InitiateMultipartResponse] = Json.writes[InitiateMultipartResponse]
}

final case class PresignPartResponse(
    uploadId: String,
    partNumber: Int,
    uploadUrl: String,
    httpMethod: String,
    expiresAt: String
)
object PresignPartResponse {
  implicit val writes: Writes[PresignPartResponse] = Json.writes[PresignPartResponse]
  def fromTicket(t: PresignedPartTicket): PresignPartResponse =
    PresignPartResponse(
      t.uploadId.toString,
      t.partNumber,
      t.uploadUrl,
      t.httpMethod,
      t.expiresAt.toString
    )
}

final case class UploadPartResponse(
    uploadId: String,
    partNumber: Int,
    etag: String,
    sizeBytes: Long
)
object UploadPartResponse {
  implicit val writes: Writes[UploadPartResponse] = Json.writes[UploadPartResponse]
}

final case class CompleteMultipartRequest(
    parts: Seq[CompletedPartInput],
    expectedSha256: Option[String]
)
object CompleteMultipartRequest {
  implicit val partFormat: Format[CompletedPartInput] = Json.format[CompletedPartInput]
  implicit val reads: Reads[CompleteMultipartRequest] = Json.reads[CompleteMultipartRequest]
}

final case class UploadDetailsResponse(
    uploadId: String,
    uploadMode: String,
    status: String,
    storageProvider: String,
    storageKey: String,
    originalFilename: String,
    contentType: String,
    expectedSizeBytes: Long,
    actualSizeBytes: Option[Long],
    sha256Checksum: Option[String],
    etag: Option[String],
    expiresAt: String
)
object UploadDetailsResponse {
  implicit val writes: Writes[UploadDetailsResponse] = Json.writes[UploadDetailsResponse]
  def fromDomain(r: FileUploadRecord): UploadDetailsResponse = UploadDetailsResponse(
    uploadId = r.id.toString,
    uploadMode = r.uploadMode.wireValue,
    status = r.status.wireValue,
    storageProvider = r.storageProvider,
    storageKey = r.storageKey,
    originalFilename = r.originalFilename,
    contentType = r.contentType,
    expectedSizeBytes = r.expectedSizeBytes,
    actualSizeBytes = r.actualSizeBytes,
    sha256Checksum = r.sha256Checksum,
    etag = r.etag,
    expiresAt = r.expiresAt.toString
  )
}
