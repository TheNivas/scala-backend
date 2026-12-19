package com.platform.actors.supervisors

import akka.actor.{Actor, ActorLogging, ActorRef, OneForOneStrategy, Props, SupervisorStrategy}
import com.platform.actors.jobs.JobEntityActor
import com.platform.repositories.contracts.JobRepository

import java.util.UUID
import javax.inject.Inject
import scala.concurrent.duration._

object JobSupervisionActor {
  final case class GetChild(
      jobId: UUID,
      jobActorType: JobEntityActor.JobActorType = JobEntityActor.NormalActor
  )

  /** Atomically resolves (or spawns) the child JobEntityActor and forwards the command in a single
    * actor turn, eliminating any passivation race between GetChild and Ask.
    */
  final case class ForwardToJob(
      jobId: UUID,
      jobActorType: JobEntityActor.JobActorType,
      command: JobEntityActor.Command
  )

  def props(jobRepository: JobRepository): Props =
    Props(new JobSupervisionActor(jobRepository))
}

class JobSupervisionActor @Inject() (jobRepository: JobRepository) extends Actor with ActorLogging {
  import JobSupervisionActor._

  override val supervisorStrategy: SupervisorStrategy =
    OneForOneStrategy(maxNrOfRetries = 5, withinTimeRange = 1.minute) {
      case _: IllegalArgumentException => SupervisorStrategy.Resume
      case _: Exception                => SupervisorStrategy.Restart
    }

  private def getOrSpawn(jobId: UUID, jobActorType: JobEntityActor.JobActorType): ActorRef = {
    val childName = s"job-${jobActorType.getClass.getSimpleName.stripSuffix("$")}-${jobId.toString}"
    context.child(childName).getOrElse {
      log.debug(s"Spawning child JobEntityActor: $childName")
      context.actorOf(JobEntityActor.props(jobId, jobActorType, jobRepository), childName)
    }
  }

  override def receive: Receive = {
    case GetChild(jobId, jobActorType) =>
      sender() ! getOrSpawn(jobId, jobActorType)

    case ForwardToJob(jobId, jobActorType, command) =>
      getOrSpawn(jobId, jobActorType).forward(command)
  }
}
