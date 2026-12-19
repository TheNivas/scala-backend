package com.platform.infrastructure.execution

import akka.actor.ActorSystem
import org.slf4j.MDC
import play.api.libs.concurrent.CustomExecutionContext

import javax.inject.{Inject, Singleton}

/**
 * Dedicated thread pool for blocking I/O (file streaming, BCrypt, S3 SDK calls)
 * with automatic SLF4J MDC propagation (requestId, traceId, spanId, jobId).
 */
@Singleton
class BlockingExecutionContext @Inject() (system: ActorSystem)
    extends CustomExecutionContext(system, "blocking-io-dispatcher") {

  override def execute(runnable: Runnable): Unit = {
    val callerMdc = MDC.getCopyOfContextMap
    super.execute(() => {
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
}
