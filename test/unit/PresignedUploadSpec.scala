package unit

import akka.actor.ActorSystem
import com.platform.infrastructure.execution.BlockingExecutionContext
import com.platform.infrastructure.storage.LocalPresignedStorageService
import org.scalatest.BeforeAndAfterAll
import org.scalatest.concurrent.ScalaFutures
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.Configuration

import java.time.Instant
import java.util.UUID
import scala.concurrent.duration._

class PresignedUploadSpec
    extends AnyFlatSpec
    with Matchers
    with ScalaFutures
    with BeforeAndAfterAll {
  private val system                                   = ActorSystem("PresignedUploadSpec")
  private val blockingEc                               = new BlockingExecutionContext(system)
  override implicit val patienceConfig: PatienceConfig = PatienceConfig(3.seconds, 50.millis)

  private val cfg = Configuration(
    "platform.storage.local.baseDir"       -> "/tmp/test-uploads",
    "platform.storage.local.publicBaseUrl" -> "http://localhost:9000",
    "platform.storage.presignSecret"       -> "unit-test-hmac-secret-with-more-than-32-bytes",
    "platform.storage.presignTtlSeconds"   -> 600L
  )
  private val service = new LocalPresignedStorageService(cfg, blockingEc)

  override def afterAll(): Unit = {
    val _ = system.terminate()
  }

  "LocalPresignedStorageService" should "issue and verify a valid HMAC single-part presigned URL" in {
    val uploadId = UUID.randomUUID()
    val ownerId  = UUID.randomUUID()
    val now      = Instant.parse("2026-12-19T10:00:00Z")

    val ticket =
      service.generatePresignedUpload(uploadId, ownerId, "text/csv", 1024L * 1024L, now).futureValue
    val sig = ticket.uploadUrl.split("sig=")(1)
    val exp = ticket.expiresAt.getEpochSecond

    service
      .verifyPresignedSignature(uploadId, "text/csv", 1024L * 1024L, exp, sig, now.plusSeconds(60))
      .isRight shouldBe true
  }

  it should "issue and verify a valid HMAC multipart part presigned URL" in {
    val uploadId = UUID.randomUUID()
    val now      = Instant.parse("2026-12-19T10:00:00Z")

    val ticket = service
      .generatePresignedPartUrl(uploadId, "uploads/u/f.bin", "local-mpu-1", partNumber = 3, now)
      .futureValue
    val sig = ticket.uploadUrl.split("sig=")(1)
    val exp = ticket.expiresAt.getEpochSecond

    service.verifyPartSignature(uploadId, 3, exp, sig, now.plusSeconds(30)).isRight shouldBe true
    service.verifyPartSignature(uploadId, 4, exp, sig, now.plusSeconds(30)).isLeft shouldBe true
  }

  it should "block path traversal attempts in resolveLocalPath" in {
    service.resolveLocalPath("../../etc/passwd").isLeft shouldBe true
  }
}
