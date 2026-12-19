package com.platform.actors.workers

import akka.actor.{Actor, ActorLogging, Props}
import akka.pattern.pipe

import scala.concurrent.{ExecutionContext, Future}

object TaskWorkerActor {
  sealed trait Command
  final case class ExecuteTask(taskId: String, payload: String) extends Command
  final case class TaskSucceeded(taskId: String, result: String)
  final case class TaskFailed(taskId: String, reason: String)

  def props(blockingEc: ExecutionContext): Props = Props(new TaskWorkerActor(blockingEc))
}

class TaskWorkerActor(blockingEc: ExecutionContext) extends Actor with ActorLogging {
  import TaskWorkerActor._
  import context.dispatcher

  override def receive: Receive = {
    case ExecuteTask(taskId, payload) =>
      val replyTo = sender()
      // Offload work to dedicated blocking/worker dispatcher; never mutate actor state in Future callback
      val work: Future[Any] = Future {
        if (payload == "POISON_PILL_SIMULATION") {
          throw new IllegalStateException(s"Simulated transient worker failure for task=$taskId")
        }
        TaskSucceeded(taskId, s"processed:${payload.length}")
      }(blockingEc)

      work.pipeTo(replyTo)(self)
  }
}
