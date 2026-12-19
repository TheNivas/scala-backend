package com.platform.errors

import javax.inject.{Inject, Singleton}
import org.slf4j.LoggerFactory
import play.api.http.HttpErrorHandler
import play.api.libs.json.{JsPath, Json, JsonValidationError, Writes}
import play.api.mvc.{RequestHeader, Result, Results}

import scala.concurrent.Future

@Singleton
class ProblemDetailsErrorHandler @Inject() () extends HttpErrorHandler {
  private val logger = LoggerFactory.getLogger(getClass)

  implicit private val fieldErrorWrites: Writes[FieldError] = Json.writes[FieldError]

  override def onClientError(
      request: RequestHeader,
      statusCode: Int,
      message: String
  ): Future[Result] = {
    val requestId = request.headers.get("X-Request-ID").getOrElse(request.id.toString)
    val body = Json.obj(
      "type"      -> s"urn:problem:http-$statusCode",
      "title"     -> "Client error",
      "status"    -> statusCode,
      "detail"    -> (if (message.nonEmpty) message else "Invalid request"),
      "instance"  -> request.path,
      "requestId" -> requestId
    )
    Future.successful(Results.Status(statusCode)(body).as("application/problem+json"))
  }

  override def onServerError(request: RequestHeader, exception: Throwable): Future[Result] = {
    val requestId = request.headers.get("X-Request-ID").getOrElse(request.id.toString)
    logger.error(s"Unhandled server error [requestId=$requestId, path=${request.path}]", exception)
    val body = Json.obj(
      "type"      -> "urn:problem:internal-error",
      "title"     -> "Internal server error",
      "status"    -> 500,
      "detail"    -> "An unexpected error occurred.",
      "instance"  -> request.path,
      "requestId" -> requestId
    )
    Future.successful(Results.InternalServerError(body).as("application/problem+json"))
  }

  def fromJsonErrors(
      jsErrors: scala.collection.Seq[(JsPath, scala.collection.Seq[JsonValidationError])],
      request: RequestHeader
  ): Result = {
    val fields = jsErrors.flatMap { case (path, errs) =>
      val fieldName = path.toString().stripPrefix("/")
      errs.map(e => FieldError(if (fieldName.nonEmpty) fieldName else "body", e.message))
    }.toSeq
    toResult(AppError.ValidationError("Request JSON validation failed", fields), request)
  }

  def toResult(error: AppError, request: RequestHeader): Result = {
    val requestId = request.headers.get("X-Request-ID").getOrElse(request.id.toString)
    val base = Json.obj(
      "type"      -> error.errorType,
      "title"     -> error.title,
      "status"    -> error.status,
      "detail"    -> error.detail,
      "instance"  -> request.path,
      "requestId" -> requestId
    )
    val body =
      if (error.fieldErrors.nonEmpty) base + ("errors" -> Json.toJson(error.fieldErrors))
      else base

    val result = Results.Status(error.status)(body).as("application/problem+json")
    error match {
      case AppError.RateLimitExceeded(_, retryAfter) =>
        result.withHeaders("Retry-After" -> retryAfter.toString)
      case _ => result
    }
  }
}
