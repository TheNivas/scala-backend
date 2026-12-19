package com.platform.errors

import play.api.http.Status

sealed trait AppError {
  def errorType: String
  def title: String
  def status: Int
  def detail: String
  def fieldErrors: Seq[FieldError] = Seq.empty
}

final case class FieldError(field: String, message: String)

object AppError {
  final case class ValidationError(
      detail: String,
      override val fieldErrors: Seq[FieldError] = Seq.empty
  ) extends AppError {
    val errorType = "urn:problem:validation-error"
    val title     = "Validation failed"
    val status    = Status.BAD_REQUEST
  }

  final case class Unauthorized(detail: String) extends AppError {
    val errorType = "urn:problem:unauthorized"
    val title     = "Authentication required"
    val status    = Status.UNAUTHORIZED
  }

  final case class Forbidden(detail: String) extends AppError {
    val errorType = "urn:problem:forbidden"
    val title     = "Insufficient permissions"
    val status    = Status.FORBIDDEN
  }

  final case class NotFound(detail: String) extends AppError {
    val errorType = "urn:problem:not-found"
    val title     = "Resource not found"
    val status    = Status.NOT_FOUND
  }

  final case class Conflict(detail: String) extends AppError {
    val errorType = "urn:problem:conflict"
    val title     = "Resource conflict"
    val status    = Status.CONFLICT
  }

  final case class RateLimitExceeded(detail: String, retryAfterSeconds: Long) extends AppError {
    val errorType = "urn:problem:rate-limit-exceeded"
    val title     = "Too many requests"
    val status    = Status.TOO_MANY_REQUESTS
  }

  final case class ServiceUnavailable(detail: String) extends AppError {
    val errorType = "urn:problem:service-unavailable"
    val title     = "Service temporarily unavailable"
    val status    = Status.SERVICE_UNAVAILABLE
  }

  final case class InternalError(detail: String = "An unexpected error occurred.")
      extends AppError {
    val errorType = "urn:problem:internal-error"
    val title     = "Internal server error"
    val status    = Status.INTERNAL_SERVER_ERROR
  }
}
