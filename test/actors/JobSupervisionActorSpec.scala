package actors

import akka.actor.{ActorRef, ActorSystem}
import akka.pattern.ask
import akka.testkit.{ImplicitSender, TestKit}
import akka.util.Timeout
import com.platform.actors.jobs.JobEntityActor
import com.platform.actors.supervisors.JobSupervisionActor
import com.platform.domain.jobs.{BackgroundJob, JobStatus}
import com.platform.domain.users.AuthenticatedPrincipal
import com.platform.errors.AppError
import com.platform.repositories.contracts.JobRepository
import org.mockito.MockitoSugar
import org.scalatest.BeforeAndAfterAll
import org.scalatest.concurrent.ScalaFutures
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike

import java.time.Instant
import java.util.UUID
import scala.concurrent.Future
import scala.concurrent.duration._

class JobSupervisionActorSpec
    extends TestKit(ActorSystem("JobSupervisionActorSpec"))
    with ImplicitSender
    with AnyWordSpecLike
    with Matchers
    with ScalaFutures
    with MockitoSugar
    with BeforeAndAfterAll {

  implicit private val askTimeout: Timeout             = Timeout(3.seconds)
  override implicit val patienceConfig: PatienceConfig = PatienceConfig(3.seconds, 50.millis)

  override def afterAll(): Unit = TestKit.shutdownActorSystem(system)

  "JobSupervisionActor" should {
    "spawn and reuse a child JobEntityActor per jobId and retrieve the job" in {
      val repo    = mock[JobRepository]
      val ownerId = UUID.randomUUID()
      val jobId   = UUID.randomUUID()
      val now     = Instant.now()
      val job = BackgroundJob(
        id = jobId,
        ownerId = ownerId,
        jobType = "CSV_IMPORT",
        status = JobStatus.Queued,
        inputReference = "uploads/test.csv",
        idempotencyKey = None,
        totalRecords = Some(100L),
        processedRecords = 0L,
        successfulRecords = 0L,
        failedRecords = 0L,
        attemptCount = 0,
        maxAttempts = 3,
        errorSummary = None,
        workerId = None,
        leaseExpiresAt = None,
        nextRetryAt = None,
        version = 1L,
        createdAt = now,
        startedAt = None,
        completedAt = None,
        updatedAt = now
      )
      val principal =
        AuthenticatedPrincipal(ownerId, "dev@example.com", Set("user"), Set("jobs:read:own"), "jwt")

      when(repo.findById(jobId)).thenReturn(Future.successful(Some(job)))

      val supervisor = system.actorOf(JobSupervisionActor.props(repo), "test-job-supervisor")
      val child1 = (supervisor ? JobSupervisionActor.GetChild(jobId, JobEntityActor.NormalActor))
        .mapTo[ActorRef]
        .futureValue
      val child2 = (supervisor ? JobSupervisionActor.GetChild(jobId, JobEntityActor.NormalActor))
        .mapTo[ActorRef]
        .futureValue

      child1 shouldBe child2

      val result =
        (child1 ? JobEntityActor.Get(principal)).mapTo[Either[AppError, BackgroundJob]].futureValue
      result shouldBe Right(job)

      val forwarded = (supervisor ? JobSupervisionActor.ForwardToJob(
        jobId,
        JobEntityActor.ReadOnlyActor,
        JobEntityActor.Get(principal)
      ))
        .mapTo[Either[AppError, BackgroundJob]]
        .futureValue
      forwarded shouldBe Right(job)
    }
  }
}
