package com.platform.actors.jobs

import akka.actor.{Actor, ActorLogging, Props, ReceiveTimeout}
import akka.pattern.pipe
import com.platform.domain.jobs.{BackgroundJob, JobErrorRecord, JobStatus}
import com.platform.domain.security.Privilege
import com.platform.domain.users.AuthenticatedPrincipal
import com.platform.errors.AppError
import com.platform.repositories.contracts.JobRepository

import java.util.UUID
import scala.concurrent.Future
import scala.concurrent.duration._

object JobEntityActor {
  sealed trait JobActorType
  case object NormalActor   extends JobActorType
  case object ReadOnlyActor extends JobActorType

  sealed trait Command
  final case class Get(principal: AuthenticatedPrincipal)    extends Command
  final case class Cancel(principal: AuthenticatedPrincipal) extends Command
  final case class Retry(principal: AuthenticatedPrincipal)  extends Command
  final case class ListErrors(principal: AuthenticatedPrincipal, limit: Int, offset: Int)
      extends Command

  def props(
      jobId: UUID,
      actorType: JobActorType,
      jobRepository: JobRepository,
      idleTimeout: FiniteDuration = 5.minutes
  ): Props =
    Props(new JobEntityActor(jobId, actorType, jobRepository, idleTimeout))
}

class JobEntityActor(
    jobId: UUID,
    actorType: JobEntityActor.JobActorType,
    jobRepository: JobRepository,
    idleTimeout: FiniteDuration
) extends Actor
    with ActorLogging {

  import JobEntityActor._
  import context.dispatcher

  override def preStart(): Unit =
    context.setReceiveTimeout(idleTimeout)

  override def receive: Receive = {
    case Get(principal) =>
      val replyTo = sender()
      val res: Future[Either[AppError, BackgroundJob]] =
        jobRepository.findById(jobId).map {
          case None => Left(AppError.NotFound(s"Job $jobId not found"))
          case Some(job)
              if job.ownerId != principal.userId && !principal
                .hasPermission(Privilege.JobsReadAny.code) =>
            Left(AppError.Forbidden("Not authorized to view this job"))
          case Some(job) => Right(job)
        }
      res.pipeTo(replyTo)(self)

    case Cancel(principal) =>
      val replyTo = sender()
      val res: Future[Either[AppError, UUID]] =
        if (actorType == ReadOnlyActor) {
          Future.successful(Left(AppError.Forbidden("ReadOnlyActor cannot mutate job state")))
        } else {
          jobRepository.findById(jobId).flatMap {
            case None => Future.successful(Left(AppError.NotFound(s"Job $jobId not found")))
            case Some(job)
                if job.ownerId != principal.userId && !principal
                  .hasPermission(Privilege.JobsManageAny.code) =>
              Future.successful(Left(AppError.Forbidden("Not authorized to cancel this job")))
            case Some(_) =>
              jobRepository.requestCancellation(jobId).map {
                case true => Right(jobId)
                case false =>
                  Left(AppError.Conflict("Job cannot be cancelled in its current state"))
              }
          }
        }
      res.pipeTo(replyTo)(self)

    case Retry(principal) =>
      val replyTo = sender()
      val res: Future[Either[AppError, UUID]] =
        if (actorType == ReadOnlyActor) {
          Future.successful(Left(AppError.Forbidden("ReadOnlyActor cannot mutate job state")))
        } else {
          jobRepository.findById(jobId).flatMap {
            case None => Future.successful(Left(AppError.NotFound(s"Job $jobId not found")))
            case Some(job)
                if job.ownerId != principal.userId && !principal
                  .hasPermission(Privilege.JobsManageAny.code) =>
              Future.successful(Left(AppError.Forbidden("Not authorized to retry this job")))
            case Some(job) if !job.status.canTransitionTo(JobStatus.Queued) =>
              Future.successful(
                Left(AppError.Conflict(s"Cannot retry job in status ${job.status.wireValue}"))
              )
            case Some(_) =>
              jobRepository.retryJob(jobId).map {
                case true => Right(jobId)
                case false =>
                  Left(AppError.Conflict("Job state changed concurrently; retry rejected"))
              }
          }
        }
      res.pipeTo(replyTo)(self)

    case ListErrors(principal, limit, offset) =>
      val replyTo = sender()
      val res: Future[Either[AppError, Seq[JobErrorRecord]]] =
        jobRepository.findById(jobId).flatMap {
          case None => Future.successful(Left(AppError.NotFound(s"Job $jobId not found")))
          case Some(job)
              if job.ownerId != principal.userId && !principal
                .hasPermission(Privilege.JobsReadAny.code) =>
            Future.successful(Left(AppError.Forbidden("Not authorized to view this job")))
          case Some(_) =>
            jobRepository.listErrors(jobId, limit, offset).map(Right(_))
        }
      res.pipeTo(replyTo)(self)

    case ReceiveTimeout =>
      log.debug(s"Passivating idle JobEntityActor for jobId=$jobId")
      context.stop(self)
  }
}
