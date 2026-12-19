package unit

import com.platform.domain.security.{Privilege, Role}
import com.platform.filters.TraceContext
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers
import play.api.test.FakeRequest

class TraceAndPrivilegeSpec extends AnyFlatSpec with Matchers {

  "TraceContext" should "extract traceId from valid W3C traceparent header" in {
    val traceId = "4bf92f3577b34da6a3ce929d0e0e4736"
    val req     = FakeRequest().withHeaders("traceparent" -> s"00-$traceId-00f067aa0ba902b7-01")
    TraceContext.extractOrGenerateTraceId(req) shouldBe traceId
  }

  it should "generate 32-hex traceId and 16-hex spanId when headers are absent" in {
    val traceId = TraceContext.extractOrGenerateTraceId(FakeRequest())
    val spanId  = TraceContext.generateSpanId()
    traceId should fullyMatch regex "^[0-9a-f]{32}$"
    spanId should fullyMatch regex "^[0-9a-f]{16}$"
  }

  "Privilege" should "resolve known codes cleanly" in {
    Privilege.fromCode("jobs:submit") shouldBe Some(Privilege.JobsSubmit)
    Privilege.fromCode("rbac:manage") shouldBe Some(Privilege.RbacManage)
    Privilege.fromCode("unknown:perm") shouldBe None
  }

  "Role" should "resolve privileges from static Role catalog" in {
    Role.fromName("admin") shouldBe Some(Role.Admin)
    Role.privilegesFor(Set("user")) shouldBe Set(
      Privilege.JobsSubmit,
      Privilege.JobsReadOwn,
      Privilege.JobsCancelOwn
    )
    Role.privilegeCodesFor(Set("auditor")) shouldBe Set("jobs:read:any")
    Role.privilegesFor(Set("admin")) shouldBe Privilege.all.toSet
  }
}
