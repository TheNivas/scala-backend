package com.platform.infrastructure.execution

import org.slf4j.MDC

import scala.concurrent.ExecutionContext

/**
 * Wraps any ExecutionContext so SLF4J MDC entries (requestId, traceId, spanId, jobId)
 * are captured on the calling thread and restored/cleared around every async Runnable.
 */
class MdcPropagatingExecutionContext(underlying: ExecutionContext) extends ExecutionContext {
  override def execute(runnable: Runnable): Unit = {
    val callerMdc = MDC.getCopyOfContextMap
    underlying.execute(() => {
      val previousMdc = MDC.getCopyOfContextMap
      try {
        if (callerMdc != null) MDC.setContextMap(callerMdc)
        else MDC.clear()
        runnable.run()
      } finally {
        if (previousMdc != null) MDC.setContextMap(previousMdc)
        else MDC.clear()
      }
    })
  }

  override def reportFailure(cause: Throwable): Unit =
    underlying.reportFailure(cause)
}
