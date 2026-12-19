package com.platform.streams

import akka.NotUsed
import akka.stream.{KillSwitches, Materializer, OverflowStrategy, UniqueKillSwitch}
import akka.stream.scaladsl.{Flow, Keep, Sink, Source}
import com.platform.domain.jobs.{BackgroundJob, JobErrorRecord}
import com.platform.observability.MetricsRegistry
import com.platform.repositories.contracts.JobRepository
import play.api.libs.json.Json

import java.time.Instant
import java.util.UUID
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}
import scala.concurrent.duration._

final case class RawRecord(index: Long, line: String)
final case class ValidatedRecord(index: Long, externalKey: String, jsonPayload: String)
final case class BatchOutcome(processed: Long, succeeded: Long, failed: Long)

@Singleton
class JobStreamPipeline @Inject() (
    jobRepository: JobRepository,
    metrics: MetricsRegistry
)(implicit mat: Materializer, ec: ExecutionContext) {

  /** Composable Akka Streams pipeline:
    *   1. Decode & validate CSV lines into Either[JobErrorRecord, ValidatedRecord] 2. Bounded
    *      backpressure buffer + groupedWithin(batchSize, 2s) 3. Parallel batch writes
    *      (`mapAsync(parallelism)`) using JDBC batch upserts 4. Serialized progress persistence
    *      (`mapAsync(1)`) to eliminate PostgreSQL row-lock contention on the shared
    *      `background_jobs` row.
    */
  def runImportPipeline(
      job: BackgroundJob,
      workerId: String,
      source: Source[RawRecord, NotUsed],
      batchSize: Int = 500,
      parallelism: Int = 4
  ): (UniqueKillSwitch, Future[BatchOutcome]) = {

    val decodeAndValidate: Flow[RawRecord, Either[JobErrorRecord, ValidatedRecord], NotUsed] =
      Flow[RawRecord].map { raw =>
        val parts = raw.line.split(",", 2)
        if (parts.length == 2 && parts(0).trim.nonEmpty && parts(1).trim.nonEmpty) {
          val extKey      = parts(0).trim
          val jsonPayload = Json.obj("value" -> parts(1).trim).toString()
          Right(ValidatedRecord(raw.index, extKey, jsonPayload))
        } else {
          Left(
            JobErrorRecord(
              id = UUID.randomUUID(),
              jobId = job.id,
              recordIndex = raw.index,
              errorCode = "MALFORMED_RECORD",
              errorMessage = "Expected CSV format: externalKey,value",
              createdAt = Instant.now()
            )
          )
        }
      }

    val parallelBatchWrite: Flow[Either[JobErrorRecord, ValidatedRecord], BatchOutcome, NotUsed] =
      Flow[Either[JobErrorRecord, ValidatedRecord]]
        .buffer(batchSize * 2, OverflowStrategy.backpressure)
        .groupedWithin(batchSize, 2.seconds)
        .mapAsync(parallelism) { batch =>
          val valid  = batch.collect { case Right(v) => (v.externalKey, v.jsonPayload) }
          val errors = batch.collect { case Left(e) => e }

          for {
            cancelled <- jobRepository.isCancelled(job.id)
            _ <-
              if (cancelled) Future.failed(new InterruptedException("Job cancelled"))
              else Future.unit
            _ <- jobRepository.insertImportedBatch(job.id, valid)
            _ <- jobRepository.insertJobErrors(errors)
          } yield {
            val okCount  = valid.size.toLong
            val errCount = errors.size.toLong
            BatchOutcome(okCount + errCount, okCount, errCount)
          }
        }

    // Serialized progress update stage: prevents concurrent row-lock contention on background_jobs
    val persistProgress: Flow[BatchOutcome, BatchOutcome, NotUsed] =
      Flow[BatchOutcome].mapAsync(1) { outcome =>
        jobRepository
          .updateProgress(
            job.id,
            workerId,
            job.version,
            outcome.processed,
            outcome.succeeded,
            outcome.failed
          )
          .map { _ =>
            metrics.recordRecords(outcome.succeeded, outcome.failed)
            outcome
          }
      }

    val aggregateSink: Sink[BatchOutcome, Future[BatchOutcome]] =
      Sink.fold(BatchOutcome(0L, 0L, 0L)) { (acc, cur) =>
        BatchOutcome(
          acc.processed + cur.processed,
          acc.succeeded + cur.succeeded,
          acc.failed + cur.failed
        )
      }

    source
      .viaMat(KillSwitches.single)(Keep.right)
      .via(decodeAndValidate)
      .via(parallelBatchWrite)
      .via(persistProgress)
      .toMat(aggregateSink)(Keep.both)
      .run()
  }
}
