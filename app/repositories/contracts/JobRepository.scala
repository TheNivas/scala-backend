package com.platform.repositories.contracts

import com.platform.domain.jobs.{BackgroundJob, JobErrorRecord, JobStatus}

import java.time.Instant
import java.util.UUID
import scala.concurrent.Future

trait JobRepository {
  def create(job: BackgroundJob): Future[BackgroundJob]
  def findById(id: UUID): Future[Option[BackgroundJob]]
  def list(
      ownerId: Option[UUID],
      status: Option[JobStatus],
      limit: Int,
      offset: Int
  ): Future[Seq[BackgroundJob]]
  def claimNextJob(workerId: String, leaseDurationSeconds: Int): Future[Option[BackgroundJob]]
  def renewLease(
      jobId: UUID,
      workerId: String,
      expectedVersion: Long,
      leaseDurationSeconds: Int
  ): Future[Boolean]
  def updateProgress(
      jobId: UUID,
      workerId: String,
      expectedVersion: Long,
      processedDelta: Long,
      successDelta: Long,
      failedDelta: Long
  ): Future[Boolean]
  def markCompleted(jobId: UUID, workerId: String, expectedVersion: Long): Future[Boolean]
  def markFailedOrRequeue(
      jobId: UUID,
      workerId: String,
      expectedVersion: Long,
      errorSummary: String,
      nextRetryAt: Option[Instant]
  ): Future[Boolean]
  def requestCancellation(jobId: UUID): Future[Boolean]
  def retryJob(jobId: UUID): Future[Boolean]
  def isCancelled(jobId: UUID): Future[Boolean]
  def requeueExpiredLeases(): Future[Int]
  def insertImportedBatch(jobId: UUID, records: Seq[(String, String)]): Future[Int]
  def insertJobErrors(errors: Seq[JobErrorRecord]): Future[Int]
  def listErrors(jobId: UUID, limit: Int, offset: Int): Future[Seq[JobErrorRecord]]
  def healthCheck(): Future[Boolean]
}
