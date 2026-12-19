package com.platform.domain.uploads

import java.time.Instant
import java.util.UUID

sealed trait UploadMode { def wireValue: String }
object UploadMode {
  case object PresignedSingle extends UploadMode { val wireValue = "PRESIGNED_SINGLE" }
  case object Direct          extends UploadMode { val wireValue = "DIRECT"           }
  case object Multipart       extends UploadMode { val wireValue = "MULTIPART"        }

  val all: Seq[UploadMode]                        = Seq(PresignedSingle, Direct, Multipart)
  def fromString(raw: String): Option[UploadMode] = all.find(_.wireValue.equalsIgnoreCase(raw))
}

sealed trait UploadStatus { def wireValue: String }
object UploadStatus {
  case object Pending    extends UploadStatus { val wireValue = "PENDING"     }
  case object InProgress extends UploadStatus { val wireValue = "IN_PROGRESS" }
  case object Uploaded   extends UploadStatus { val wireValue = "UPLOADED"    }
  case object Ready      extends UploadStatus { val wireValue = "READY"       }
  case object Failed     extends UploadStatus { val wireValue = "FAILED"      }
  case object Aborted    extends UploadStatus { val wireValue = "ABORTED"     }
  case object Expired    extends UploadStatus { val wireValue = "EXPIRED"     }

  val all: Seq[UploadStatus] = Seq(Pending, InProgress, Uploaded, Ready, Failed, Aborted, Expired)
  def fromString(raw: String): Option[UploadStatus] = all.find(_.wireValue.equalsIgnoreCase(raw))
}

final case class FileUploadRecord(
    id: UUID,
    ownerId: UUID,
    storageProvider: String,
    uploadMode: UploadMode,
    storageKey: String,
    externalUploadId: Option[String],
    originalFilename: String,
    contentType: String,
    expectedSizeBytes: Long,
    actualSizeBytes: Option[Long],
    sha256Checksum: Option[String],
    etag: Option[String],
    status: UploadStatus,
    expiresAt: Instant,
    createdAt: Instant,
    updatedAt: Instant
)

final case class UploadPartRecord(
    uploadId: UUID,
    partNumber: Int,
    etag: String,
    sizeBytes: Long,
    sha256Checksum: Option[String]
)

final case class PresignedUploadTicket(
    uploadId: UUID,
    storageProvider: String,
    storageKey: String,
    uploadUrl: String,
    httpMethod: String,
    requiredHeaders: Map[String, String],
    maxBytes: Long,
    expiresAt: Instant
)

final case class PresignedPartTicket(
    uploadId: UUID,
    partNumber: Int,
    uploadUrl: String,
    httpMethod: String,
    expiresAt: Instant
)

final case class CompletedPartInput(
    partNumber: Int,
    etag: String
)

final case class StoredFileResult(
    bytesWritten: Long,
    sha256Hex: String,
    etag: String
)
