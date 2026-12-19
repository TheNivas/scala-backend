package streams

import akka.actor.ActorSystem
import akka.stream.scaladsl.Source
import akka.testkit.TestKit
import com.platform.domain.jobs.{BackgroundJob, JobErrorRecord, JobStatus}
import com.platform.observability.MetricsRegistry
import com.platform.repositories.contracts.JobRepository
import com.platform.streams.{JobStreamPipeline, RawRecord}
import org.mockito.ArgumentMatchersSugar._
import org.mockito.MockitoSugar
import org.scalatest.BeforeAndAfterAll
import org.scalatest.concurrent.ScalaFutures
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike

import java.time.Instant
import java.util.UUID
import scala.concurrent.Future
import scala.concurrent.duration._

class JobStreamPipelineSpec
    extends TestKit(ActorSystem("JobStreamPipelineSpec"))
    with AnyWordSpecLike
    with Matchers
    with ScalaFutures
    with MockitoSugar
    with BeforeAndAfterAll {

  implicit private val ec                              = system.dispatcher
  override implicit val patienceConfig: PatienceConfig = PatienceConfig(5.seconds, 50.millis)

  override def afterAll(): Unit = TestKit.shutdownActorSystem(system)

  "JobStreamPipeline" should {
    "batch valid records and record malformed lines without failing the stream" in {
      val repo    = mock[JobRepository]
      val metrics = new MetricsRegistry()
      val job = BackgroundJob(
        id = UUID.randomUUID(),
        ownerId = UUID.randomUUID(),
        jobType = "CSV_IMPORT",
        status = JobStatus.Running,
        inputReference = "/tmp/sample.csv",
        idempotencyKey = None,
        totalRecords = Some(3L),
        processedRecords = 0L,
        successfulRecords = 0L,
        failedRecords = 0L,
        attemptCount = 1,
        maxAttempts = 3,
        errorSummary = None,
        workerId = Some("w-1"),
        leaseExpiresAt = None,
        nextRetryAt = None,
        version = 2L,
        createdAt = Instant.now(),
        startedAt = Some(Instant.now()),
        completedAt = None,
        updatedAt = Instant.now()
      )

      when(repo.isCancelled(job.id)).thenReturn(Future.successful(false))
      when(repo.insertImportedBatch(eqTo(job.id), any[Seq[(String, String)]]))
        .thenReturn(Future.successful(2))
      when(repo.insertJobErrors(any[Seq[JobErrorRecord]])).thenReturn(Future.successful(1))
      when(
        repo.updateProgress(eqTo(job.id), eqTo("w-1"), eqTo(2L), any[Long], any[Long], any[Long])
      ).thenReturn(Future.successful(true))

      val pipeline = new JobStreamPipeline(repo, metrics)
      val source = Source(
        List(
          RawRecord(1L, "k1,alpha"),
          RawRecord(2L, "malformed_line_without_comma"),
          RawRecord(3L, "k2,beta")
        )
      )

      val (_, doneF) =
        pipeline.runImportPipeline(job, "w-1", source, batchSize = 10, parallelism = 2)
      val outcome = doneF.futureValue

      outcome.processed shouldBe 3L
      outcome.succeeded shouldBe 2L
      outcome.failed shouldBe 1L
    }
  }
}
