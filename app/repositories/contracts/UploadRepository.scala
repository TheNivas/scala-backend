package com.platform.repositories.contracts

import com.platform.domain.uploads.{FileUploadRecord, UploadPartRecord}

import java.util.UUID
import scala.concurrent.Future

trait UploadRepository {
  def create(record: FileUploadRecord): Future[FileUploadRecord]
  def findById(id: UUID): Future[Option[FileUploadRecord]]
  def findByStorageKey(storageKey: String): Future[Option[FileUploadRecord]]
  def markUploaded(
      id: UUID,
      actualSizeBytes: Long,
      sha256Checksum: Option[String],
      etag: Option[String]
  ): Future[Boolean]
  def markReady(
      id: UUID,
      actualSizeBytes: Long,
      sha256Checksum: Option[String],
      etag: Option[String]
  ): Future[Boolean]
  def markFailed(id: UUID): Future[Boolean]
  def markAborted(id: UUID): Future[Boolean]
  def upsertPart(part: UploadPartRecord): Future[Unit]
  def listParts(uploadId: UUID): Future[Seq[UploadPartRecord]]
}
