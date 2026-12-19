package unit

import com.platform.security.jwt.JwtService
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.Configuration

import java.time.Instant
import java.util.UUID

class JwtServiceSpec extends AnyFlatSpec with Matchers {
  private val cfg = Configuration(
    "platform.jwt.issuer"           -> "scala-backend-platform",
    "platform.jwt.audience"         -> "scala-backend-api",
    "platform.jwt.signingSecret"    -> "test-secret-key-with-at-least-32-characters-length",
    "platform.jwt.accessTtlSeconds" -> 900L
  )
  private val jwtService = new JwtService(cfg)

  "JwtService" should "issue and validate a well-formed access token" in {
    val userId = UUID.randomUUID()
    val now    = Instant.parse("2026-12-19T00:00:00Z")
    val token =
      jwtService.issueAccessToken(userId, "dev@example.com", Set("user"), Set("jobs:submit"), now)
    val parsed = jwtService.validateAccessToken(token, now.plusSeconds(60))

    parsed.isRight shouldBe true
    parsed.toOption.get.subject shouldBe userId
    parsed.toOption.get.permissions should contain("jobs:submit")
  }

  it should "reject an expired access token" in {
    val now = Instant.parse("2026-12-19T00:00:00Z")
    val token =
      jwtService.issueAccessToken(UUID.randomUUID(), "dev@example.com", Set("user"), Set.empty, now)
    jwtService.validateAccessToken(token, now.plusSeconds(1000)).isLeft shouldBe true
  }
}
