package unit

import com.platform.domain.jobs.JobStatus
import org.scalatest.flatspec.AnyFlatSpec
import org.scalatest.matchers.should.Matchers

class JobStatusSpec extends AnyFlatSpec with Matchers {

  "JobStatus" should "allow legal state transitions" in {
    JobStatus.Queued.canTransitionTo(JobStatus.Running) shouldBe true
    JobStatus.Queued.canTransitionTo(JobStatus.Cancelled) shouldBe true
    JobStatus.Running.canTransitionTo(JobStatus.Completed) shouldBe true
    JobStatus.Running.canTransitionTo(JobStatus.Failed) shouldBe true
    JobStatus.Failed.canTransitionTo(JobStatus.Queued) shouldBe true
  }

  it should "reject illegal transitions from terminal states" in {
    JobStatus.Completed.canTransitionTo(JobStatus.Running) shouldBe false
    JobStatus.Completed.canTransitionTo(JobStatus.Cancelled) shouldBe false
    JobStatus.Cancelled.canTransitionTo(JobStatus.Queued) shouldBe false
  }
}
