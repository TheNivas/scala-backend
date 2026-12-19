package com.platform.controllers

import akka.actor.ActorRef
import akka.pattern.ask
import akka.util.Timeout
import com.platform.actions.{AuthenticatedAction, AuthorizationAction}
import com.platform.actors.jobs.JobEntityActor
import com.platform.actors.supervisors.JobSupervisionActor
import com.platform.api.dto._
import com.platform.domain.jobs.{BackgroundJob, JobErrorRecord, JobStatus}
import com.platform.domain.security.Privilege
import com.platform.domain.uploads.UploadStatus
import com.platform.errors.{AppError, ProblemDetailsErrorHandler}
import com.platform.infrastructure.redis.{RateLimitPolicy, RedisRateLimiter}
import com.platform.repositories.contracts.{JobRepository, UploadRepository}
import org.slf4j.LoggerFactory
import play.api.libs.json.{JsValue, Json}
import play.api.mvc.{AbstractController, Action, AnyContent, ControllerComponents}

import java.sql.SQLException
import java.time.Instant
import java.util.UUID
import javax.inject.{Inject, Named, Singleton}
import scala.concurrent.{ExecutionContext, Future}
import scala.concurrent.duration._

@Singleton
class JobController @Inject() (
    cc: ControllerComponents,
    authAction: AuthenticatedAction,
    permissionAction: AuthorizationAction,
    @Named("job-supervision-actor") jobSupervisionActor: ActorRef,
    jobRepository: JobRepository,
    uploadRepository: UploadRepository,
    rateLimiter: RedisRateLimiter,
    errorHandler: ProblemDetailsErrorHandler
)(implicit ec: ExecutionContext)
    extends AbstractController(cc) {

  private val log                          = LoggerFactory.getLogger(getClass)
  implicit private val askTimeout: Timeout = Timeout(5.seconds)
  private val jobSubmitPolicy =
    RateLimitPolicy("job_submit", capacity = 10, refillPerSecond = 0.5, failClosed = true)

  def submit: Action[JsValue] =
    (authAction andThen permissionAction.checkUserPermission(Seq(Privilege.JobsSubmit)))
      .async(parse.json) { implicit req =>
        req.body
          .validate[SubmitJobRequest]
          .fold(
            errors => Future.successful(errorHandler.fromJsonErrors(errors, req)),
            payload =>
              rateLimiter.check(req.principal.userId.toString, jobSubmitPolicy).flatMap { decision =>
                if (!decision.allowed) {
                  Future.successful(
                    errorHandler.toResult(
                      AppError.RateLimitExceeded(
                        "Job submission rate limit exceeded",
                        decision.retryAfterSeconds
                      ),
                      req
                    )
                  )
                } else {
                  // Validate that inputReference points to a READY upload owned by the caller (blocks IDOR/SSRF)
                  uploadRepository.findByStorageKey(payload.inputReference).flatMap {
                    case None =>
                      Future.successful(
                        errorHandler.toResult(
                          AppError.NotFound("Referenced upload storageKey not found"),
                          req
                        )
                      )
                    case Some(upload)
                        if upload.ownerId != req.principal.userId && !req.principal
                          .hasPermission(Privilege.JobsManageAny.code) =>
                      Future.successful(
                        errorHandler.toResult(
                          AppError.Forbidden("Not authorized to process this upload"),
                          req
                        )
                      )
                    case Some(upload) if upload.status != UploadStatus.Ready =>
                      Future.successful(
                        errorHandler.toResult(
                          AppError.Conflict(
                            s"Upload must be READY before job submission (current: ${upload.status.wireValue})"
                          ),
                          req
                        )
                      )
                    case Some(_) =>
                      val now = Instant.now()
                      val job = BackgroundJob(
                        id = UUID.randomUUID(),
                        ownerId = req.principal.userId,
                        jobType = payload.jobType,
                        status = JobStatus.Queued,
                        inputReference = payload.inputReference,
                        idempotencyKey = payload.idempotencyKey,
                        totalRecords = payload.totalRecords,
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
                      jobRepository
                        .create(job)
                        .map { created =>
                          val statusUrl = s"/api/v1/jobs/${created.id}"
                          Accepted(
                            Json.toJson(
                              JobAcceptedResponse(
                                created.id.toString,
                                created.status.wireValue,
                                statusUrl
                              )
                            )
                          )
                            .withHeaders("Location" -> statusUrl)
                        }
                        .recover {
                          case ex: SQLException if ex.getSQLState == "23505" =>
                            errorHandler.toResult(
                              AppError.Conflict("A job with this idempotencyKey already exists"),
                              req
                            )
                        }
                  }
                }
              }
          )
      }

  def list(status: Option[String], limit: Int, offset: Int): Action[AnyContent] =
    (authAction andThen permissionAction.checkAnyPermission(
      Seq(Privilege.JobsReadOwn, Privilege.JobsReadAny)
    )).async { implicit req =>
      val canReadAny = req.principal.hasPermission(Privilege.JobsReadAny.code)
      val ownerScope = if (canReadAny) None else Some(req.principal.userId)
      val statusOpt  = status.flatMap(JobStatus.fromString)
      jobRepository.list(ownerScope, statusOpt, limit, offset).map { jobs =>
        Ok(Json.toJson(JobListResponse(jobs.map(JobResponse.fromDomain))))
      }
    }

  def get(id: UUID): Action[AnyContent] = authAction.async { implicit req =>
    log.info("Retrieving Job {}", id)
    (jobSupervisionActor ? JobSupervisionActor.ForwardToJob(
      id,
      JobEntityActor.NormalActor,
      JobEntityActor.Get(req.principal)
    ))
      .mapTo[Either[AppError, BackgroundJob]]
      .map {
        case Left(err)  => errorHandler.toResult(err, req)
        case Right(job) => Ok(Json.toJson(JobResponse.fromDomain(job)))
      }
  }

  def progress(id: UUID): Action[AnyContent] = authAction.async { implicit req =>
    log.info("Retrieving Job progress {}", id)
    (jobSupervisionActor ? JobSupervisionActor.ForwardToJob(
      id,
      JobEntityActor.ReadOnlyActor,
      JobEntityActor.Get(req.principal)
    ))
      .mapTo[Either[AppError, BackgroundJob]]
      .map {
        case Left(err) => errorHandler.toResult(err, req)
        case Right(job) =>
          val pct = job.totalRecords
            .filter(_ > 0)
            .map(t => math.min(100.0, (job.processedRecords.toDouble / t) * 100.0))
          Ok(
            Json.toJson(
              JobProgressResponse(
                jobId = job.id.toString,
                status = job.status.wireValue,
                totalRecords = job.totalRecords,
                processedRecords = job.processedRecords,
                successfulRecords = job.successfulRecords,
                failedRecords = job.failedRecords,
                percentComplete = pct
              )
            )
          )
      }
  }

  def cancel(id: UUID): Action[AnyContent] = authAction.async { implicit req =>
    log.info("Cancelling Job {}", id)
    (jobSupervisionActor ? JobSupervisionActor.ForwardToJob(
      id,
      JobEntityActor.NormalActor,
      JobEntityActor.Cancel(req.principal)
    ))
      .mapTo[Either[AppError, UUID]]
      .map {
        case Left(err)    => errorHandler.toResult(err, req)
        case Right(jobId) => Ok(Json.toJson(JobStatusActionResponse(jobId.toString, "CANCELLED")))
      }
  }

  def retry(id: UUID): Action[AnyContent] = authAction.async { implicit req =>
    log.info("Retrying Job {}", id)
    (jobSupervisionActor ? JobSupervisionActor.ForwardToJob(
      id,
      JobEntityActor.NormalActor,
      JobEntityActor.Retry(req.principal)
    ))
      .mapTo[Either[AppError, UUID]]
      .map {
        case Left(err) => errorHandler.toResult(err, req)
        case Right(jobId) =>
          Accepted(Json.toJson(JobStatusActionResponse(jobId.toString, "QUEUED")))
      }
  }

  def errors(id: UUID, limit: Int, offset: Int): Action[AnyContent] = authAction.async {
    implicit req =>
      log.info("Retrieving Job errors {}", id)
      (jobSupervisionActor ? JobSupervisionActor.ForwardToJob(
        id,
        JobEntityActor.ReadOnlyActor,
        JobEntityActor.ListErrors(req.principal, limit, offset)
      ))
        .mapTo[Either[AppError, Seq[JobErrorRecord]]]
        .map {
          case Left(err) => errorHandler.toResult(err, req)
          case Right(errs) =>
            Ok(Json.toJson(JobErrorListResponse(errs.map(JobErrorResponse.fromDomain))))
        }
  }
}
