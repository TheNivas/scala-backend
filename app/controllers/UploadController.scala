package com.platform.controllers

import akka.stream.{IOResult, Materializer}
import akka.stream.scaladsl.{FileIO, Flow, Keep, Sink}
import akka.util.ByteString
import com.platform.actions.{AuthenticatedAction, AuthorizationAction}
import com.platform.api.dto._
import com.platform.domain.security.Privilege
import com.platform.domain.uploads._
import com.platform.errors.{AppError, FieldError, ProblemDetailsErrorHandler}
import com.platform.infrastructure.execution.BlockingExecutionContext
import com.platform.infrastructure.redis.{RateLimitPolicy, RedisRateLimiter}
import com.platform.infrastructure.storage.ObjectStorageService
import com.platform.repositories.contracts.UploadRepository
import play.api.Configuration
import play.api.libs.json.{JsValue, Json}
import play.api.libs.streams.Accumulator
import play.api.mvc._

import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

@Singleton
class UploadController @Inject() (
    cc: ControllerComponents,
    authAction: AuthenticatedAction,
    permissionAction: AuthorizationAction,
    uploadRepository: UploadRepository,
    storageService: ObjectStorageService,
    rateLimiter: RedisRateLimiter,
    errorHandler: ProblemDetailsErrorHandler,
    config: Configuration,
    blockingEc: BlockingExecutionContext
)(implicit ec: ExecutionContext, mat: Materializer)
    extends AbstractController(cc) {

  private val maxAllowedBytes: Long      = config.get[Long]("platform.storage.maxUploadBytes")
  private val maxDirectUploadBytes: Long = config.get[Long]("platform.storage.maxDirectUploadBytes")
  private val urlTtlSeconds: Long        = config.get[Long]("platform.storage.presignTtlSeconds")
  private val allowedContentTypes =
    Set("text/csv", "application/json", "application/x-ndjson", "application/octet-stream")
  private val uploadRatePolicy =
    RateLimitPolicy("upload_presign", capacity = 20, refillPerSecond = 1.0, failClosed = true)

  private val canSubmit =
    authAction andThen permissionAction.checkUserPermission(Seq(Privilege.JobsSubmit))

  def createPresignedUrl: Action[JsValue] = canSubmit.async(parse.json) { implicit req =>
    req.body
      .validate[PresignUploadRequest]
      .fold(
        errors => Future.successful(errorHandler.fromJsonErrors(errors, req)),
        payload =>
          rateLimiter.check(req.principal.userId.toString, uploadRatePolicy).flatMap { decision =>
            if (!decision.allowed) {
              Future.successful(
                errorHandler.toResult(
                  AppError.RateLimitExceeded(
                    "Upload presign rate limit exceeded",
                    decision.retryAfterSeconds
                  ),
                  req
                )
              )
            } else {
              validateMetadata(
                payload.filename,
                payload.contentType,
                payload.sizeBytes,
                maxAllowedBytes
              ) match {
                case Left(err) => Future.successful(errorHandler.toResult(err, req))
                case Right(_) =>
                  val uploadId = UUID.randomUUID()
                  val now      = Instant.now()
                  for {
                    ticket <- storageService.generatePresignedUpload(
                      uploadId,
                      req.principal.userId,
                      payload.contentType,
                      payload.sizeBytes,
                      now
                    )
                    record = FileUploadRecord(
                      id = uploadId,
                      ownerId = req.principal.userId,
                      storageProvider = ticket.storageProvider,
                      uploadMode = UploadMode.PresignedSingle,
                      storageKey = ticket.storageKey,
                      externalUploadId = None,
                      originalFilename = sanitizeFilename(payload.filename),
                      contentType = payload.contentType,
                      expectedSizeBytes = payload.sizeBytes,
                      actualSizeBytes = None,
                      sha256Checksum = None,
                      etag = None,
                      status = UploadStatus.Pending,
                      expiresAt = ticket.expiresAt,
                      createdAt = now,
                      updatedAt = now
                    )
                    _ <- uploadRepository.create(record)
                  } yield Created(Json.toJson(PresignUploadResponse.fromTicket(ticket)))
              }
            }
          }
      )
  }

  def uploadContent(
      uploadId: UUID,
      expires: Long,
      sig: String
  ): Action[Either[AppError, StoredFileResult]] =
    Action.async(localSingleUploadParser(uploadId, expires, sig)) { implicit req =>
      req.body match {
        case Left(err) => Future.successful(errorHandler.toResult(err, req))
        case Right(stored) =>
          uploadRepository
            .markUploaded(uploadId, stored.bytesWritten, Some(stored.sha256Hex), Some(stored.etag))
            .map {
              case true =>
                Ok(
                  Json.toJson(
                    UploadedContentResponse(
                      uploadId.toString,
                      "UPLOADED",
                      stored.bytesWritten,
                      stored.sha256Hex,
                      stored.etag
                    )
                  )
                )
              case false =>
                errorHandler.toResult(AppError.Conflict("Upload expired or already completed"), req)
            }
      }
    }

  def completeUpload(uploadId: UUID): Action[JsValue] = authAction.async(parse.json) {
    implicit req =>
      req.body
        .validate[CompleteUploadRequest]
        .fold(
          errors => Future.successful(errorHandler.fromJsonErrors(errors, req)),
          payload =>
            uploadRepository.findById(uploadId).flatMap {
              case None =>
                Future.successful(
                  errorHandler.toResult(AppError.NotFound(s"Upload $uploadId not found"), req)
                )
              case Some(record)
                  if record.ownerId != req.principal.userId && !req.principal
                    .hasPermission(Privilege.JobsManageAny.code) =>
                Future.successful(
                  errorHandler
                    .toResult(AppError.Forbidden("Not authorized to complete this upload"), req)
                )
              case Some(record) if record.storageProvider == "s3" =>
                storageService.verifyRemoteObject(record.storageKey).flatMap {
                  case Left(err) => Future.successful(errorHandler.toResult(err, req))
                  case Right(meta) =>
                    uploadRepository
                      .markReady(uploadId, meta.sizeBytes, record.sha256Checksum, Some(meta.etag))
                      .map { _ =>
                        Ok(
                          Json.toJson(
                            UploadReadyResponse(
                              uploadId = record.id.toString,
                              uploadMode = record.uploadMode.wireValue,
                              status = "READY",
                              storageProvider = record.storageProvider,
                              storageKey = record.storageKey,
                              actualSizeBytes = Some(meta.sizeBytes),
                              sha256Checksum = record.sha256Checksum,
                              etag = Some(meta.etag)
                            )
                          )
                        )
                      }
                }
              case Some(record) if record.status != UploadStatus.Uploaded =>
                Future.successful(
                  errorHandler.toResult(
                    AppError.Conflict(
                      s"Upload cannot be finalized from status ${record.status.wireValue}"
                    ),
                    req
                  )
                )
              case Some(record) =>
                val checksumMismatch = payload.expectedSha256
                  .exists(exp => !record.sha256Checksum.exists(_.equalsIgnoreCase(exp)))
                if (checksumMismatch) {
                  uploadRepository
                    .markFailed(uploadId)
                    .map(_ =>
                      errorHandler
                        .toResult(AppError.ValidationError("SHA-256 checksum mismatch"), req)
                    )
                } else {
                  uploadRepository
                    .markReady(
                      uploadId,
                      record.actualSizeBytes.getOrElse(record.expectedSizeBytes),
                      record.sha256Checksum,
                      record.etag
                    )
                    .map {
                      case true =>
                        Ok(
                          Json.toJson(
                            UploadReadyResponse(
                              uploadId = record.id.toString,
                              uploadMode = record.uploadMode.wireValue,
                              status = "READY",
                              storageProvider = record.storageProvider,
                              storageKey = record.storageKey,
                              actualSizeBytes = record.actualSizeBytes,
                              sha256Checksum = record.sha256Checksum,
                              etag = record.etag
                            )
                          )
                        )
                      case false =>
                        errorHandler
                          .toResult(AppError.Conflict("Upload state changed concurrently"), req)
                    }
                }
            }
        )
  }

  def directUpload(filename: String): Action[Either[AppError, (Path, StoredFileResult)]] =
    canSubmit.async(directStreamingParser(maxDirectUploadBytes)) { implicit req =>
      val contentType = req.contentType.getOrElse("application/octet-stream")
      if (!allowedContentTypes.contains(contentType)) {
        req.body.foreach { case (tmp, _) => Future(Files.deleteIfExists(tmp))(blockingEc) }
        Future.successful(
          errorHandler.toResult(
            AppError.ValidationError(s"Unsupported Content-Type: $contentType"),
            req
          )
        )
      } else {
        req.body match {
          case Left(err) =>
            Future.successful(errorHandler.toResult(err, req))
          case Right((tempPath, streamed)) =>
            val uploadId   = UUID.randomUUID()
            val now        = Instant.now()
            val storageKey = storageService.buildStorageKey(req.principal.userId, uploadId)
            for {
              stored <- storageService.storeDirectFile(
                storageKey,
                contentType,
                tempPath,
                streamed.bytesWritten,
                streamed.sha256Hex
              )
              record = FileUploadRecord(
                id = uploadId,
                ownerId = req.principal.userId,
                storageProvider = storageService.providerName,
                uploadMode = UploadMode.Direct,
                storageKey = storageKey,
                externalUploadId = None,
                originalFilename = sanitizeFilename(filename),
                contentType = contentType,
                expectedSizeBytes = stored.bytesWritten,
                actualSizeBytes = Some(stored.bytesWritten),
                sha256Checksum = Some(stored.sha256Hex),
                etag = Some(stored.etag),
                status = UploadStatus.Ready,
                expiresAt = now.plusSeconds(urlTtlSeconds),
                createdAt = now,
                updatedAt = now
              )
              _ <- uploadRepository.create(record)
            } yield Created(
              Json.toJson(
                UploadReadyResponse(
                  uploadId = uploadId.toString,
                  uploadMode = UploadMode.Direct.wireValue,
                  status = "READY",
                  storageProvider = storageService.providerName,
                  storageKey = storageKey,
                  actualSizeBytes = Some(stored.bytesWritten),
                  sha256Checksum = Some(stored.sha256Hex),
                  etag = Some(stored.etag)
                )
              )
            )
        }
      }
    }

  def initiateMultipart: Action[JsValue] = canSubmit.async(parse.json) { implicit req =>
    req.body
      .validate[InitiateMultipartRequest]
      .fold(
        errors => Future.successful(errorHandler.fromJsonErrors(errors, req)),
        payload =>
          validateMetadata(
            payload.filename,
            payload.contentType,
            payload.totalSizeBytes,
            maxAllowedBytes
          ) match {
            case Left(err) => Future.successful(errorHandler.toResult(err, req))
            case Right(_) =>
              val uploadId   = UUID.randomUUID()
              val now        = Instant.now()
              val storageKey = storageService.buildStorageKey(req.principal.userId, uploadId)
              for {
                extUploadId <- storageService
                  .initiateMultipartUpload(storageKey, payload.contentType)
                record = FileUploadRecord(
                  id = uploadId,
                  ownerId = req.principal.userId,
                  storageProvider = storageService.providerName,
                  uploadMode = UploadMode.Multipart,
                  storageKey = storageKey,
                  externalUploadId = Some(extUploadId),
                  originalFilename = sanitizeFilename(payload.filename),
                  contentType = payload.contentType,
                  expectedSizeBytes = payload.totalSizeBytes,
                  actualSizeBytes = None,
                  sha256Checksum = None,
                  etag = None,
                  status = UploadStatus.InProgress,
                  expiresAt = now.plusSeconds(86400),
                  createdAt = now,
                  updatedAt = now
                )
                _ <- uploadRepository.create(record)
              } yield Created(
                Json.toJson(
                  InitiateMultipartResponse(
                    uploadId = uploadId.toString,
                    uploadMode = UploadMode.Multipart.wireValue,
                    storageProvider = storageService.providerName,
                    storageKey = storageKey,
                    externalUploadId = extUploadId,
                    status = "IN_PROGRESS"
                  )
                )
              )
          }
      )
  }

  def presignMultipartPart(uploadId: UUID, partNumber: Int): Action[AnyContent] = authAction.async {
    implicit req =>
      if (partNumber < 1 || partNumber > 10000) {
        Future.successful(
          errorHandler.toResult(
            AppError.ValidationError("partNumber must be between 1 and 10000"),
            req
          )
        )
      } else {
        uploadRepository.findById(uploadId).flatMap {
          case None =>
            Future.successful(
              errorHandler.toResult(AppError.NotFound(s"Upload $uploadId not found"), req)
            )
          case Some(rec)
              if rec.ownerId != req.principal.userId && !req.principal
                .hasPermission(Privilege.JobsManageAny.code) =>
            Future.successful(errorHandler.toResult(AppError.Forbidden("Not authorized"), req))
          case Some(rec)
              if rec.uploadMode != UploadMode.Multipart || rec.status != UploadStatus.InProgress =>
            Future.successful(
              errorHandler
                .toResult(AppError.Conflict("Upload is not an active multipart session"), req)
            )
          case Some(rec) =>
            storageService
              .generatePresignedPartUrl(
                uploadId,
                rec.storageKey,
                rec.externalUploadId.getOrElse(""),
                partNumber
              )
              .map(ticket => Ok(Json.toJson(PresignPartResponse.fromTicket(ticket))))
        }
      }
  }

  def uploadMultipartPart(
      uploadId: UUID,
      partNumber: Int,
      expires: Long,
      sig: String
  ): Action[Either[AppError, StoredFileResult]] =
    Action.async(localPartUploadParser(uploadId, partNumber, expires, sig)) { implicit req =>
      req.body match {
        case Left(err) => Future.successful(errorHandler.toResult(err, req))
        case Right(stored) =>
          val part = UploadPartRecord(
            uploadId,
            partNumber,
            stored.etag,
            stored.bytesWritten,
            Some(stored.sha256Hex)
          )
          uploadRepository.upsertPart(part).map { _ =>
            Ok(
              Json.toJson(
                UploadPartResponse(uploadId.toString, partNumber, stored.etag, stored.bytesWritten)
              )
            )
              .withHeaders("ETag" -> stored.etag)
          }
      }
    }

  def completeMultipart(uploadId: UUID): Action[JsValue] = authAction.async(parse.json) {
    implicit req =>
      req.body
        .validate[CompleteMultipartRequest]
        .fold(
          errors => Future.successful(errorHandler.fromJsonErrors(errors, req)),
          payload =>
            if (payload.parts.isEmpty) {
              Future.successful(
                errorHandler
                  .toResult(AppError.ValidationError("At least one part is required"), req)
              )
            } else {
              uploadRepository.findById(uploadId).flatMap {
                case None =>
                  Future.successful(
                    errorHandler.toResult(AppError.NotFound(s"Upload $uploadId not found"), req)
                  )
                case Some(rec)
                    if rec.ownerId != req.principal.userId && !req.principal
                      .hasPermission(Privilege.JobsManageAny.code) =>
                  Future
                    .successful(errorHandler.toResult(AppError.Forbidden("Not authorized"), req))
                case Some(rec)
                    if rec.uploadMode != UploadMode.Multipart || rec.status != UploadStatus.InProgress =>
                  Future.successful(
                    errorHandler
                      .toResult(AppError.Conflict("Upload is not an active multipart session"), req)
                  )
                case Some(rec) =>
                  storageService
                    .completeMultipartUpload(
                      uploadId,
                      rec.storageKey,
                      rec.externalUploadId.getOrElse(""),
                      payload.parts
                    )
                    .flatMap {
                      case Left(err) => Future.successful(errorHandler.toResult(err, req))
                      case Right(stored) =>
                        val shaOpt = Option(stored.sha256Hex).filter(_.nonEmpty)
                        uploadRepository
                          .markReady(uploadId, stored.bytesWritten, shaOpt, Some(stored.etag))
                          .map { _ =>
                            Ok(
                              Json.toJson(
                                UploadReadyResponse(
                                  uploadId = uploadId.toString,
                                  uploadMode = rec.uploadMode.wireValue,
                                  status = "READY",
                                  storageProvider = rec.storageProvider,
                                  storageKey = rec.storageKey,
                                  actualSizeBytes = Some(stored.bytesWritten),
                                  sha256Checksum = shaOpt,
                                  etag = Some(stored.etag)
                                )
                              )
                            )
                          }
                    }
              }
            }
        )
  }

  def abortMultipart(uploadId: UUID): Action[AnyContent] = authAction.async { implicit req =>
    uploadRepository.findById(uploadId).flatMap {
      case None =>
        Future
          .successful(errorHandler.toResult(AppError.NotFound(s"Upload $uploadId not found"), req))
      case Some(rec)
          if rec.ownerId != req.principal.userId && !req.principal
            .hasPermission(Privilege.JobsManageAny.code) =>
        Future.successful(errorHandler.toResult(AppError.Forbidden("Not authorized"), req))
      case Some(rec) =>
        for {
          _ <- storageService
            .abortMultipartUpload(uploadId, rec.storageKey, rec.externalUploadId.getOrElse(""))
          _ <- uploadRepository.markAborted(uploadId)
        } yield NoContent
    }
  }

  def getUpload(uploadId: UUID): Action[AnyContent] = authAction.async { implicit req =>
    uploadRepository.findById(uploadId).map {
      case None => errorHandler.toResult(AppError.NotFound(s"Upload $uploadId not found"), req)
      case Some(rec)
          if rec.ownerId != req.principal.userId && !req.principal
            .hasPermission(Privilege.JobsReadAny.code) =>
        errorHandler.toResult(AppError.Forbidden("Not authorized"), req)
      case Some(rec) => Ok(Json.toJson(UploadDetailsResponse.fromDomain(rec)))
    }
  }

  private def localSingleUploadParser(
      uploadId: UUID,
      expires: Long,
      sig: String
  ): BodyParser[Either[AppError, StoredFileResult]] =
    BodyParser("local-presigned-single") { rh =>
      Accumulator.flatten {
        uploadRepository.findById(uploadId).map {
          case None =>
            Accumulator.done(Right(Left(AppError.NotFound(s"Upload $uploadId not found"))))
          case Some(rec) if rec.status != UploadStatus.Pending =>
            Accumulator
              .done(Right(Left(AppError.Conflict(s"Upload is in status ${rec.status.wireValue}"))))
          case Some(rec) =>
            val verified = for {
              _ <- storageService.verifyPresignedSignature(
                uploadId,
                rh.contentType.getOrElse(""),
                rec.expectedSizeBytes,
                expires,
                sig
              )
              path <- storageService.resolveLocalPath(rec.storageKey)
            } yield path
            verified match {
              case Left(err)        => Accumulator.done(Right(Left(err)))
              case Right(targetDir) => streamToFile(targetDir, rec.expectedSizeBytes)
            }
        }
      }
    }

  private def localPartUploadParser(
      uploadId: UUID,
      partNumber: Int,
      expires: Long,
      sig: String
  ): BodyParser[Either[AppError, StoredFileResult]] =
    BodyParser("local-multipart-part") { _ =>
      val verified = for {
        _    <- storageService.verifyPartSignature(uploadId, partNumber, expires, sig)
        path <- storageService.resolveLocalPartPath(uploadId, partNumber)
      } yield path
      verified match {
        case Left(err)       => Accumulator.done(Right(Left(err)))
        case Right(partPath) => streamToFile(partPath, maxAllowedBytes)
      }
    }

  private def directStreamingParser(
      maxBytes: Long
  ): BodyParser[Either[AppError, (Path, StoredFileResult)]] =
    BodyParser("direct-upload-stream") { _ =>
      val tmpFile = Files.createTempFile("platform-direct-", ".upload")
      streamToFile(tmpFile, maxBytes).map {
        case Right(Right(res)) => Right(Right((tmpFile, res)))
        case Right(Left(err))  => Right(Left(err))
        case Left(res)         => Left(res)
      }
    }

  private def streamToFile(
      targetPath: Path,
      maxBytes: Long
  ): Accumulator[ByteString, Either[Result, Either[AppError, StoredFileResult]]] = {
    val digest  = MessageDigest.getInstance("SHA-256")
    val counter = new AtomicLong(0L)

    val hashAndCap: Flow[ByteString, ByteString, akka.NotUsed] = Flow[ByteString].map { chunk =>
      if (counter.addAndGet(chunk.size.toLong) > maxBytes) {
        throw new IllegalArgumentException(s"Payload exceeds limit of $maxBytes bytes")
      }
      digest.update(chunk.asByteBuffer)
      chunk
    }

    val sink: Sink[ByteString, Future[IOResult]] =
      hashAndCap.toMat(FileIO.toPath(targetPath))(Keep.right)
    Accumulator(sink)
      .mapFuture { ioRes =>
        if (ioRes.status.isSuccess) {
          val hex = digest.digest().map("%02x".format(_)).mkString
          Future.successful(Right(Right(StoredFileResult(counter.get(), hex, s""""$hex""""))))
        } else {
          Future(Files.deleteIfExists(targetPath))(blockingEc).map(_ =>
            Right(Left(AppError.ValidationError("Stream write failed")))
          )
        }
      }
      .recoverWith { case NonFatal(ex) =>
        Future(Files.deleteIfExists(targetPath))(blockingEc).map(_ =>
          Right(Left(AppError.ValidationError(Option(ex.getMessage).getOrElse("Upload aborted"))))
        )
      }
  }

  private def validateMetadata(
      filename: String,
      contentType: String,
      sizeBytes: Long,
      maxBytes: Long
  ): Either[AppError, Unit] = {
    val errs = Seq.newBuilder[FieldError]
    if (filename.trim.isEmpty) errs += FieldError("filename", "Filename must not be empty")
    if (!allowedContentTypes.contains(contentType))
      errs += FieldError("contentType", s"Allowed: ${allowedContentTypes.mkString(", ")}")
    if (sizeBytes <= 0 || sizeBytes > maxBytes)
      errs += FieldError("sizeBytes", s"Must be between 1 and $maxBytes bytes")
    val list = errs.result()
    Either.cond(list.isEmpty, (), AppError.ValidationError("Invalid upload parameters", list))
  }

  private def sanitizeFilename(raw: String): String =
    raw.replaceAll("[^a-zA-Z0-9._-]", "_").take(255)
}
