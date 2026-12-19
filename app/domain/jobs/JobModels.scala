package com.platform.domain.jobs

import java.time.Instant
import java.util.UUID

sealed trait JobStatus {
  def wireValue: String
  def canTransitionTo(next: JobStatus): Boolean
}

object JobStatus {
  case object Queued extends JobStatus {
    val wireValue = "QUEUED"
    def canTransitionTo(next: JobStatus): Boolean =
      next == Running || next == Cancelled
  }
  case object Running extends JobStatus {
    val wireValue = "RUNNING"
    def canTransitionTo(next: JobStatus): Boolean =
      next == Completed || next == Failed || next == Cancelled || next == Queued
  }
  case object Completed extends JobStatus {
    val wireValue                                 = "COMPLETED"
    def canTransitionTo(next: JobStatus): Boolean = false
  }
  case object Failed extends JobStatus {
    val wireValue                                 = "FAILED"
    def canTransitionTo(next: JobStatus): Boolean = next == Queued
  }
  case object Cancelled extends JobStatus {
    val wireValue                                 = "CANCELLED"
    def canTransitionTo(next: JobStatus): Boolean = false
  }

  val all: Seq[JobStatus] = Seq(Queued, Running, Completed, Failed, Cancelled)

  def fromString(raw: String): Option[JobStatus] =
    all.find(_.wireValue.equalsIgnoreCase(raw))
}

final case class BackgroundJob(
    id: UUID,
    ownerId: UUID,
    jobType: String,
    status: JobStatus,
    inputReference: String,
    idempotencyKey: Option[String],
    totalRecords: Option[Long],
    processedRecords: Long,
    successfulRecords: Long,
    failedRecords: Long,
    attemptCount: Int,
    maxAttempts: Int,
    errorSummary: Option[String],
    workerId: Option[String],
    leaseExpiresAt: Option[Instant],
    nextRetryAt: Option[Instant],
    version: Long,
    createdAt: Instant,
    startedAt: Option[Instant],
    completedAt: Option[Instant],
    updatedAt: Instant
)

final case class JobErrorRecord(
    id: UUID,
    jobId: UUID,
    recordIndex: Long,
    errorCode: String,
    errorMessage: String,
    createdAt: Instant
)

final case class JobProgress(
    jobId: UUID,
    status: JobStatus,
    totalRecords: Option[Long],
    processedRecords: Long,
    successfulRecords: Long,
    failedRecords: Long,
    percentComplete: Option[Double]
)
