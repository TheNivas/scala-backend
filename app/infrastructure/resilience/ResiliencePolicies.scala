package com.platform.infrastructure.resilience

import akka.actor.Scheduler
import akka.pattern.{after, CircuitBreaker}

import scala.concurrent.{ExecutionContext, Future}
import scala.concurrent.duration._
import scala.util.Random
import scala.util.control.NonFatal

final case class RetryPolicy(
    maxAttempts: Int,
    initialDelay: FiniteDuration,
    maxDelay: FiniteDuration,
    jitterFactor: Double = 0.2
) {
  require(maxAttempts >= 1, "maxAttempts must be >= 1")
  require(jitterFactor >= 0.0 && jitterFactor <= 1.0, "jitterFactor must be in [0.0, 1.0]")

  def nextDelay(attempt: Int): FiniteDuration = {
    val expMillis    = (initialDelay.toMillis * math.pow(2.0, math.max(0, attempt - 1))).toLong
    val cappedMillis = math.min(expMillis, maxDelay.toMillis)
    val jitterSpan   = (cappedMillis * jitterFactor).toLong
    val jitter       = if (jitterSpan > 0) Random.nextLong(jitterSpan * 2) - jitterSpan else 0L
    math.max(1L, cappedMillis + jitter).millis
  }
}

object ResiliencePolicies {
  def createCircuitBreaker(
      scheduler: Scheduler,
      maxFailures: Int = 5,
      callTimeout: FiniteDuration = 5.seconds,
      resetTimeout: FiniteDuration = 30.seconds
  )(implicit ec: ExecutionContext): CircuitBreaker =
    new CircuitBreaker(scheduler, maxFailures, callTimeout, resetTimeout)

  def withBoundedRetry[T](
      policy: RetryPolicy,
      isRetryable: Throwable => Boolean
  )(operation: => Future[T])(implicit ec: ExecutionContext, scheduler: Scheduler): Future[T] = {
    def loop(attempt: Int): Future[T] =
      operation.recoverWith {
        case NonFatal(ex) if attempt < policy.maxAttempts && isRetryable(ex) =>
          val delay = policy.nextDelay(attempt)
          after(delay, scheduler)(loop(attempt + 1))
      }

    loop(1)
  }
}
