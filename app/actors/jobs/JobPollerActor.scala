package com.platform.actors.jobs

import akka.actor.{Actor, ActorLogging, Cancellable, Props, Timers}
import akka.pattern.pipe
import akka.stream.UniqueKillSwitch
import akka.stream.scaladsl.Framing
import akka.util.ByteString
import com.platform.domain.jobs.BackgroundJob
import com.platform.infrastructure.resilience.RetryPolicy
import com.platform.infrastructure.storage.ObjectStorageService
import com.platform.observability.MetricsRegistry
import com.platform.repositories.contracts.JobRepository
import com.platform.streams.{BatchOutcome, JobStreamPipeline, RawRecord}

import java.time.Instant
import java.util.UUID
import scala.collection.mutable
import scala.concurrent.ExecutionContext
import scala.concurrent.duration._
import scala.util.control.NonFatal

object JobPollerActor {
  private case object PollTickKey
  private case object LeaseReaperTickKey
  private case object PollTick
  private case object ReapExpiredLeases
  private final case class JobClaimed(job: Option[BackgroundJob])
  private final case class RenewLeaseTick(jobId: UUID, version: Long)
  private final case class JobFinished(job: BackgroundJob, outcome: Either[Throwable, BatchOutcome])
  final case class CancelLocalJob(jobId: UUID)
  case object StopPolling

  def props(
      workerId: String,
      leaseDurationSeconds: Int,
      heartbeatIntervalSeconds: Int,
      maxConcurrentJobs: Int,
      batchSize: Int,
      parallelism: Int,
      jobRepository: JobRepository,
      storageService: ObjectStorageService,
      pipeline: JobStreamPipeline,
      metrics: MetricsRegistry
  )(implicit ec: ExecutionContext): Props =
    Props(
      new JobPollerActor(
        workerId,
        leaseDurationSeconds,
        heartbeatIntervalSeconds,
        maxConcurrentJobs,
        batchSize,
        parallelism,
        jobRepository,
        storageService,
        pipeline,
        metrics
      )
    )
}

class JobPollerActor(
    workerId: String,
    leaseDurationSeconds: Int,
    heartbeatIntervalSeconds: Int,
    maxConcurrentJobs: Int,
    batchSize: Int,
    parallelism: Int,
    jobRepository: JobRepository,
    storageService: ObjectStorageService,
    pipeline: JobStreamPipeline,
    metrics: MetricsRegistry
)(implicit ec: ExecutionContext)
    extends Actor
    with Timers
    with ActorLogging {

  import JobPollerActor._

  private val activeJobs = mutable.Map.empty[UUID, (UniqueKillSwitch, Cancellable)]
  private val retryPolicy =
    RetryPolicy(maxAttempts = 3, initialDelay = 5.seconds, maxDelay = 5.minutes)
  private var shuttingDown   = false
  private var inFlightClaims = 0

  override def preStart(): Unit = {
    timers.startTimerWithFixedDelay(PollTickKey, PollTick, 2.seconds)
    timers.startTimerWithFixedDelay(LeaseReaperTickKey, ReapExpiredLeases, 30.seconds)
  }

  override def postStop(): Unit = {
    activeJobs.values.foreach { case (ks, hb) => hb.cancel(); ks.shutdown() }
    activeJobs.clear()
  }

  override def receive: Receive = {
    case PollTick if !shuttingDown && (activeJobs.size + inFlightClaims) < maxConcurrentJobs =>
      inFlightClaims += 1
      jobRepository
        .claimNextJob(workerId, leaseDurationSeconds)
        .map(JobClaimed)
        .recover { case NonFatal(_) => JobClaimed(None) }
        .pipeTo(self)

    case ReapExpiredLeases =>
      jobRepository.requeueExpiredLeases().recover { case NonFatal(ex) =>
        log.error(ex, "Failed to reap expired job leases")
        0
      }

    case JobClaimed(Some(job)) =>
      inFlightClaims = math.max(0, inFlightClaims - 1)
      startJobStream(job)
    case JobClaimed(None) =>
      inFlightClaims = math.max(0, inFlightClaims - 1)

    case RenewLeaseTick(jobId, version) if activeJobs.contains(jobId) =>
      jobRepository.renewLease(jobId, workerId, version, leaseDurationSeconds).foreach { renewed =>
        if (!renewed) {
          log.warning(s"Lost lease for job=$jobId; aborting local stream")
          self ! CancelLocalJob(jobId)
        }
      }

    case CancelLocalJob(jobId) =>
      activeJobs.remove(jobId).foreach { case (ks, hb) =>
        hb.cancel()
        ks.abort(new InterruptedException("Job cancelled or lease lost"))
        metrics.decActiveJobs()
      }

    case JobFinished(job, Right(_)) =>
      cleanupJob(job.id)
      jobRepository.markCompleted(job.id, workerId, job.version)
      metrics.recordJobTerminal("COMPLETED")

    case JobFinished(job, Left(ex)) =>
      cleanupJob(job.id)
      val retryable = !ex.isInstanceOf[InterruptedException] && job.attemptCount < job.maxAttempts
      val nextRetry =
        if (retryable)
          Some(Instant.now().plusMillis(retryPolicy.nextDelay(job.attemptCount).toMillis))
        else None
      jobRepository.markFailedOrRequeue(
        job.id,
        workerId,
        job.version,
        Option(ex.getMessage).getOrElse("Unknown error"),
        nextRetry
      )
      if (!retryable) metrics.recordJobTerminal("FAILED")

    case StopPolling =>
      shuttingDown = true
      timers.cancel(PollTickKey)
  }

  /** Streams seamlessly from either Local disk or AWS S3 via ObjectStorageService.openSource(). */
  private def startJobStream(job: BackgroundJob): Unit =
    storageService.openSource(job.inputReference) match {
      case Left(err) =>
        self ! JobFinished(job, Left(new IllegalArgumentException(err.detail)))
      case Right(byteSource) =>
        val lineSource = byteSource
          .via(
            Framing.delimiter(ByteString("\n"), maximumFrameLength = 65536, allowTruncation = true)
          )
          .map(_.utf8String)
          .zipWithIndex
          .map { case (line, idx) => RawRecord(idx + 1, line) }
          .mapMaterializedValue(_ => akka.NotUsed)

        val (killSwitch, doneF) =
          pipeline.runImportPipeline(job, workerId, lineSource, batchSize, parallelism)
        val heartbeat = context.system.scheduler.scheduleWithFixedDelay(
          heartbeatIntervalSeconds.seconds,
          heartbeatIntervalSeconds.seconds,
          self,
          RenewLeaseTick(job.id, job.version)
        )
        activeJobs.put(job.id, (killSwitch, heartbeat))
        metrics.incActiveJobs()

        doneF
          .map(outcome => JobFinished(job, Right(outcome)))
          .recover { case NonFatal(ex) => JobFinished(job, Left(ex)) }
          .pipeTo(self)
    }

  private def cleanupJob(jobId: UUID): Unit =
    activeJobs.remove(jobId).foreach { case (_, hb) =>
      hb.cancel()
      metrics.decActiveJobs()
    }
}
