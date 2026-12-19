package com.platform.repositories.slick

import com.platform.domain.uploads.{FileUploadRecord, UploadPartRecord, UploadStatus}
import com.platform.repositories.contracts.UploadRepository
import com.platform.repositories.slick.tables.PlatformSlickTables
import play.api.db.slick.{DatabaseConfigProvider, HasDatabaseConfigProvider}
import slick.jdbc.JdbcProfile

import java.time.Instant
import java.util.UUID
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class SlickUploadRepository @Inject() (
    protected val dbConfigProvider: DatabaseConfigProvider
)(implicit ec: ExecutionContext)
    extends UploadRepository
    with HasDatabaseConfigProvider[JdbcProfile]
    with PlatformSlickTables {

  import profile.api._

  // --- Lifted Embedding Queries ---

  override def create(record: FileUploadRecord): Future[FileUploadRecord] =
    db.run(fileUploadsTable += record).map(_ => record)

  override def findById(id: UUID): Future[Option[FileUploadRecord]] =
    db.run(fileUploadsTable.filter(_.id === id).result.headOption)

  override def findByStorageKey(storageKey: String): Future[Option[FileUploadRecord]] =
    db.run(fileUploadsTable.filter(_.storageKey === storageKey).result.headOption)

  override def markFailed(id: UUID): Future[Boolean] = {
    val eligible = Seq(UploadStatus.Pending, UploadStatus.InProgress, UploadStatus.Uploaded)
    val q = fileUploadsTable
      .filter(u => u.id === id && u.status.inSet(eligible))
      .map(u => (u.status, u.updatedAt))
      .update((UploadStatus.Failed, Instant.now()))
    db.run(q).map(_ == 1)
  }

  override def markAborted(id: UUID): Future[Boolean] = {
    val eligible = Seq(UploadStatus.Pending, UploadStatus.InProgress)
    val q = fileUploadsTable
      .filter(u => u.id === id && u.status.inSet(eligible))
      .map(u => (u.status, u.updatedAt))
      .update((UploadStatus.Aborted, Instant.now()))
    db.run(q).map(_ == 1)
  }

  override def listParts(uploadId: UUID): Future[Seq[UploadPartRecord]] =
    db.run(fileUploadPartsTable.filter(_.uploadId === uploadId).sortBy(_.partNumber.asc).result)

  // --- Plain SQL for COALESCE updates & PostgreSQL ON CONFLICT DO UPDATE ---

  override def markUploaded(
      id: UUID,
      actualSizeBytes: Long,
      sha256Checksum: Option[String],
      etag: Option[String]
  ): Future[Boolean] = {
    val q = sqlu"""
      UPDATE file_uploads
      SET status = 'UPLOADED',
          actual_size_bytes = $actualSizeBytes,
          sha256_checksum = COALESCE($sha256Checksum, sha256_checksum),
          etag = COALESCE($etag, etag),
          updated_at = NOW()
      WHERE id = ${id.toString}::uuid
        AND status IN ('PENDING', 'IN_PROGRESS')
        AND expires_at > NOW()
    """
    db.run(q).map(_ == 1)
  }

  override def markReady(
      id: UUID,
      actualSizeBytes: Long,
      sha256Checksum: Option[String],
      etag: Option[String]
  ): Future[Boolean] = {
    val q = sqlu"""
      UPDATE file_uploads
      SET status = 'READY',
          actual_size_bytes = $actualSizeBytes,
          sha256_checksum = COALESCE($sha256Checksum, sha256_checksum),
          etag = COALESCE($etag, etag),
          updated_at = NOW()
      WHERE id = ${id.toString}::uuid
        AND status IN ('PENDING', 'IN_PROGRESS', 'UPLOADED')
    """
    db.run(q).map(_ == 1)
  }

  override def upsertPart(part: UploadPartRecord): Future[Unit] = {
    val q = sqlu"""
      INSERT INTO file_upload_parts (upload_id, part_number, etag, size_bytes, sha256_checksum)
      VALUES (${part.uploadId.toString}::uuid, ${part.partNumber}, ${part.etag}, ${part.sizeBytes}, ${part.sha256Checksum})
      ON CONFLICT (upload_id, part_number)
      DO UPDATE SET etag = EXCLUDED.etag, size_bytes = EXCLUDED.size_bytes, sha256_checksum = EXCLUDED.sha256_checksum
    """
    db.run(q).map(_ => ())
  }
}
