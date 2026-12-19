package com.platform.repositories.slick

import com.platform.domain.jobs.{BackgroundJob, JobErrorRecord, JobStatus}
import com.platform.repositories.contracts.JobRepository
import com.platform.repositories.slick.tables.PlatformSlickTables
import play.api.db.slick.{DatabaseConfigProvider, HasDatabaseConfigProvider}
import slick.jdbc.{GetResult, JdbcProfile}

import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class SlickJobRepository @Inject() (
    protected val dbConfigProvider: DatabaseConfigProvider
)(implicit ec: ExecutionContext)
    extends JobRepository
    with HasDatabaseConfigProvider[JdbcProfile]
    with PlatformSlickTables {

  import profile.api._

  implicit private val getJobResult: GetResult[BackgroundJob] = GetResult { r =>
    BackgroundJob(
      id = UUID.fromString(r.nextString()),
      ownerId = UUID.fromString(r.nextString()),
      jobType = r.nextString(),
      status = JobStatus.fromString(r.nextString()).getOrElse(JobStatus.Failed),
      inputReference = r.nextString(),
      idempotencyKey = r.nextStringOption(),
      totalRecords = r.nextLongOption(),
      processedRecords = r.nextLong(),
      successfulRecords = r.nextLong(),
      failedRecords = r.nextLong(),
      attemptCount = r.nextInt(),
      maxAttempts = r.nextInt(),
      errorSummary = r.nextStringOption(),
      workerId = r.nextStringOption(),
      leaseExpiresAt = r.nextTimestampOption().map(_.toInstant),
      nextRetryAt = r.nextTimestampOption().map(_.toInstant),
      version = r.nextLong(),
      createdAt = r.nextTimestamp().toInstant,
      startedAt = r.nextTimestampOption().map(_.toInstant),
      completedAt = r.nextTimestampOption().map(_.toInstant),
      updatedAt = r.nextTimestamp().toInstant
    )
  }

  implicit private val getJobErrorResult: GetResult[JobErrorRecord] = GetResult { r =>
    JobErrorRecord(
      id = UUID.fromString(r.nextString()),
      jobId = UUID.fromString(r.nextString()),
      recordIndex = r.nextLong(),
      errorCode = r.nextString(),
      errorMessage = r.nextString(),
      createdAt = r.nextTimestamp().toInstant
    )
  }

  private val jobSelectCols =
    """id::text, owner_id::text, job_type, status, input_reference, idempotency_key,
      |total_records, processed_records, successful_records, failed_records,
      |attempt_count, max_attempts, error_summary, worker_id, lease_expires_at,
      |next_retry_at, version, created_at, started_at, completed_at, updated_at""".stripMargin

  override def create(job: BackgroundJob): Future[BackgroundJob] = {
    val action = sql"""
      INSERT INTO background_jobs (
        id, owner_id, job_type, status, input_reference, idempotency_key,
        total_records, max_attempts, created_at, updated_at
      ) VALUES (
        ${job.id.toString}::uuid, ${job.ownerId.toString}::uuid, ${job.jobType}, ${job.status.wireValue},
        ${job.inputReference}, ${job.idempotencyKey}, ${job.totalRecords}, ${job.maxAttempts},
        ${Timestamp.from(job.createdAt)}, ${Timestamp.from(job.updatedAt)}
      )
      RETURNING #$jobSelectCols
    """.as[BackgroundJob].head
    db.run(action)
  }

  override def findById(id: UUID): Future[Option[BackgroundJob]] =
    db.run(
      sql"""SELECT #$jobSelectCols FROM background_jobs WHERE id = ${id.toString}::uuid"""
        .as[BackgroundJob]
        .headOption
    )

  override def list(
      ownerId: Option[UUID],
      status: Option[JobStatus],
      limit: Int,
      offset: Int
  ): Future[Seq[BackgroundJob]] = {
    val ownerParam  = ownerId.map(_.toString)
    val statusParam = status.map(_.wireValue)
    val safeLimit   = math.min(math.max(limit, 1), 100)
    val safeOffset  = math.max(offset, 0)
    val q = sql"""
      SELECT #$jobSelectCols FROM background_jobs
      WHERE ($ownerParam::uuid IS NULL OR owner_id = $ownerParam::uuid)
        AND ($statusParam::text IS NULL OR status = $statusParam)
      ORDER BY created_at DESC
      LIMIT $safeLimit OFFSET $safeOffset
    """.as[BackgroundJob]
    db.run(q)
  }

  /** Atomic job claiming via PostgreSQL FOR UPDATE SKIP LOCKED with fencing version bump. */
  override def claimNextJob(
      workerId: String,
      leaseDurationSeconds: Int
  ): Future[Option[BackgroundJob]] = {
    val action = sql"""
      WITH candidate AS (
        SELECT id FROM background_jobs
        WHERE status = 'QUEUED'
          AND (next_retry_at IS NULL OR next_retry_at <= NOW())
        ORDER BY created_at ASC
        FOR UPDATE SKIP LOCKED
        LIMIT 1
      )
      UPDATE background_jobs j
      SET status           = 'RUNNING',
          worker_id        = $workerId,
          attempt_count    = j.attempt_count + 1,
          lease_expires_at = NOW() + ($leaseDurationSeconds || ' seconds')::interval,
          started_at       = COALESCE(j.started_at, NOW()),
          version          = j.version + 1,
          updated_at       = NOW()
      FROM candidate
      WHERE j.id = candidate.id
      RETURNING #$jobSelectCols
    """.as[BackgroundJob].headOption
    db.run(action.transactionally)
  }

  override def renewLease(
      jobId: UUID,
      workerId: String,
      expectedVersion: Long,
      leaseDurationSeconds: Int
  ): Future[Boolean] = {
    val action = sqlu"""
      UPDATE background_jobs
      SET lease_expires_at = NOW() + ($leaseDurationSeconds || ' seconds')::interval,
          updated_at = NOW()
      WHERE id = ${jobId.toString}::uuid
        AND status = 'RUNNING'
        AND worker_id = $workerId
        AND version = $expectedVersion
    """
    db.run(action).map(_ == 1)
  }

  override def updateProgress(
      jobId: UUID,
      workerId: String,
      expectedVersion: Long,
      processedDelta: Long,
      successDelta: Long,
      failedDelta: Long
  ): Future[Boolean] = {
    val action = sqlu"""
      UPDATE background_jobs
      SET processed_records  = processed_records + $processedDelta,
          successful_records = successful_records + $successDelta,
          failed_records     = failed_records + $failedDelta,
          updated_at         = NOW()
      WHERE id = ${jobId.toString}::uuid
        AND status = 'RUNNING'
        AND worker_id = $workerId
        AND version = $expectedVersion
    """
    db.run(action).map(_ == 1)
  }

  override def markCompleted(
      jobId: UUID,
      workerId: String,
      expectedVersion: Long
  ): Future[Boolean] = {
    val action = sqlu"""
      UPDATE background_jobs
      SET status = 'COMPLETED',
          completed_at = NOW(),
          lease_expires_at = NULL,
          version = version + 1,
          updated_at = NOW()
      WHERE id = ${jobId.toString}::uuid
        AND status = 'RUNNING'
        AND worker_id = $workerId
        AND version = $expectedVersion
    """
    db.run(action).map(_ == 1)
  }

  override def markFailedOrRequeue(
      jobId: UUID,
      workerId: String,
      expectedVersion: Long,
      errorSummary: String,
      nextRetryAt: Option[Instant]
  ): Future[Boolean] = {
    val nextStatus = if (nextRetryAt.isDefined) "QUEUED" else "FAILED"
    val retryTs    = nextRetryAt.map(Timestamp.from)
    val action = sqlu"""
      UPDATE background_jobs
      SET status = $nextStatus,
          error_summary = $errorSummary,
          next_retry_at = $retryTs,
          lease_expires_at = NULL,
          worker_id = NULL,
          version = version + 1,
          updated_at = NOW()
      WHERE id = ${jobId.toString}::uuid
        AND status = 'RUNNING'
        AND worker_id = $workerId
        AND version = $expectedVersion
    """
    db.run(action).map(_ == 1)
  }

  override def requestCancellation(jobId: UUID): Future[Boolean] = {
    val action = sqlu"""
      UPDATE background_jobs
      SET status = 'CANCELLED',
          lease_expires_at = NULL,
          completed_at = NOW(),
          version = version + 1,
          updated_at = NOW()
      WHERE id = ${jobId.toString}::uuid
        AND status IN ('QUEUED', 'RUNNING')
    """
    db.run(action).map(_ == 1)
  }

  override def retryJob(jobId: UUID): Future[Boolean] = {
    val action = sqlu"""
      UPDATE background_jobs
      SET status = 'QUEUED',
          next_retry_at = NULL,
          worker_id = NULL,
          lease_expires_at = NULL,
          error_summary = NULL,
          version = version + 1,
          updated_at = NOW()
      WHERE id = ${jobId.toString}::uuid
        AND status = 'FAILED'
    """
    db.run(action).map(_ == 1)
  }

  override def isCancelled(jobId: UUID): Future[Boolean] =
    db.run(
      sql"""SELECT status = 'CANCELLED' FROM background_jobs WHERE id = ${jobId.toString}::uuid"""
        .as[Boolean]
        .headOption
    ).map(_.getOrElse(true))

  override def requeueExpiredLeases(): Future[Int] = {
    val action = sqlu"""
      UPDATE background_jobs
      SET status = CASE WHEN attempt_count < max_attempts THEN 'QUEUED' ELSE 'FAILED' END,
          error_summary = CASE WHEN attempt_count < max_attempts THEN error_summary ELSE 'Lease expired after max attempts' END,
          worker_id = NULL,
          lease_expires_at = NULL,
          version = version + 1,
          updated_at = NOW()
      WHERE status = 'RUNNING'
        AND lease_expires_at < NOW()
    """
    db.run(action)
  }

  /** Idempotent JDBC batch upsert (`addBatch` + `executeBatch`) using PostgreSQL ON CONFLICT DO
    * NOTHING. Executes a 500-row batch in a single JDBC batch round-trip instead of 500 individual
    * statements.
    */
  override def insertImportedBatch(jobId: UUID, records: Seq[(String, String)]): Future[Int] =
    if (records.isEmpty) Future.successful(0)
    else {
      val sql =
        """INSERT INTO imported_records (job_id, external_key, payload)
          |VALUES (?::uuid, ?, ?::jsonb)
          |ON CONFLICT (job_id, external_key) DO NOTHING""".stripMargin

      val action = SimpleDBIO { ctx =>
        val ps = ctx.connection.prepareStatement(sql)
        try {
          val jobIdStr = jobId.toString
          records.foreach { case (extKey, jsonPayload) =>
            ps.setString(1, jobIdStr)
            ps.setString(2, extKey)
            ps.setString(3, jsonPayload)
            ps.addBatch()
          }
          ps.executeBatch().count(_ > 0)
        } finally
          ps.close()
      }
      db.run(action.transactionally)
    }

  /** Lifted Embedding batch insert (`++=`) for per-record validation errors. */
  override def insertJobErrors(errors: Seq[JobErrorRecord]): Future[Int] =
    if (errors.isEmpty) Future.successful(0)
    else db.run((jobErrorsTable ++= errors).transactionally).map(_.getOrElse(errors.size))

  /** Lifted Embedding paginated query with compile-time type safety. */
  override def listErrors(jobId: UUID, limit: Int, offset: Int): Future[Seq[JobErrorRecord]] = {
    val safeLimit  = math.min(math.max(limit, 1), 200)
    val safeOffset = math.max(offset, 0)
    val q = jobErrorsTable
      .filter(_.jobId === jobId)
      .sortBy(_.recordIndex.asc)
      .drop(safeOffset)
      .take(safeLimit)
      .result
    db.run(q)
  }

  override def healthCheck(): Future[Boolean] =
    db.run(sql"""SELECT 1""".as[Int].headOption).map(_.contains(1)).recover { case _ => false }
}
