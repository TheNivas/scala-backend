package com.platform.actors.supervisors

import akka.actor.{
  Actor,
  ActorLogging,
  ActorRef,
  OneForOneStrategy,
  Props,
  SupervisorStrategy,
  Terminated
}
import akka.routing.{ActorRefRoutee, RoundRobinRoutingLogic, Router}
import com.platform.actors.workers.TaskWorkerActor

import scala.concurrent.ExecutionContext
import scala.concurrent.duration._

object WorkerPoolSupervisor {
  final case class HealthCheck()
  final case class PoolHealth(activeWorkers: Int)

  def props(poolSize: Int, blockingEc: ExecutionContext): Props =
    Props(new WorkerPoolSupervisor(poolSize, blockingEc))
}

class WorkerPoolSupervisor(poolSize: Int, blockingEc: ExecutionContext)
    extends Actor
    with ActorLogging {
  import WorkerPoolSupervisor._

  override val supervisorStrategy: SupervisorStrategy =
    OneForOneStrategy(maxNrOfRetries = 5, withinTimeRange = 1.minute) {
      case _: IllegalArgumentException => SupervisorStrategy.Resume
      case _: IllegalStateException    => SupervisorStrategy.Restart
      case _: Exception                => SupervisorStrategy.Restart
    }

  private var router: Router = {
    val routees = Vector.fill(poolSize) {
      val worker = context.actorOf(TaskWorkerActor.props(blockingEc))
      context.watch(worker)
      ActorRefRoutee(worker)
    }
    Router(RoundRobinRoutingLogic(), routees)
  }

  override def receive: Receive = {
    case cmd: TaskWorkerActor.Command =>
      router.route(cmd, sender())

    case HealthCheck() =>
      sender() ! PoolHealth(router.routees.size)

    case Terminated(deadWorker: ActorRef) =>
      log.warning(s"Worker terminated: ${deadWorker.path.name}; spawning replacement")
      router = router.removeRoutee(deadWorker)
      val replacement = context.actorOf(TaskWorkerActor.props(blockingEc))
      context.watch(replacement)
      router = router.addRoutee(replacement)
  }
}
