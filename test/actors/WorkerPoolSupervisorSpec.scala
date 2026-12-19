package actors

import akka.actor.ActorSystem
import akka.testkit.{ImplicitSender, TestKit}
import com.platform.actors.supervisors.WorkerPoolSupervisor
import com.platform.actors.workers.TaskWorkerActor
import org.scalatest.BeforeAndAfterAll
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpecLike

import scala.concurrent.duration._

class WorkerPoolSupervisorSpec
    extends TestKit(ActorSystem("WorkerPoolSupervisorSpec"))
    with ImplicitSender
    with AnyWordSpecLike
    with Matchers
    with BeforeAndAfterAll {

  override def afterAll(): Unit = TestKit.shutdownActorSystem(system)

  "WorkerPoolSupervisor" should {
    "route tasks to workers and report healthy pool size" in {
      val supervisor = system.actorOf(WorkerPoolSupervisor.props(3, system.dispatcher))
      supervisor ! WorkerPoolSupervisor.HealthCheck()
      expectMsg(3.seconds, WorkerPoolSupervisor.PoolHealth(3))

      supervisor ! TaskWorkerActor.ExecuteTask("t-1", "hello")
      expectMsg(3.seconds, TaskWorkerActor.TaskSucceeded("t-1", "processed:5"))
    }
  }
}
