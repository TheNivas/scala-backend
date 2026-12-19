package com.platform.filters

import akka.stream.Materializer
import com.platform.observability.MetricsRegistry
import org.slf4j.{LoggerFactory, MDC}
import play.api.http.DefaultHttpFilters
import play.api.mvc.{Filter, RequestHeader, Result}
import play.api.routing.Router
import play.filters.cors.CORSFilter
import play.filters.hosts.AllowedHostsFilter

import java.security.SecureRandom
import java.util.UUID
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

object TraceContext {
  private val random = new SecureRandom()
  // W3C Trace Context: 00-<32-hex-traceId>-<16-hex-parentSpanId>-<2-hex-flags>
  private val TraceParentRegex = "^[0-9a-f]{2}-([0-9a-f]{32})-([0-9a-f]{16})-[0-9a-f]{2}$".r

  def extractOrGenerateTraceId(rh: RequestHeader): String =
    rh.headers
      .get("traceparent")
      .map(_.trim.toLowerCase)
      .collect { case TraceParentRegex(traceId, _) => traceId }
      .orElse(rh.headers.get("X-Trace-Id").map(_.trim).filter(_.matches("^[0-9a-fA-F]{16,32}$")))
      .getOrElse(randomHex(16))

  def generateSpanId(): String = randomHex(8)

  /** Extracts real client IP honoring X-Forwarded-For / X-Real-IP behind reverse proxies. */
  def extractClientIp(rh: RequestHeader): String =
    rh.headers
      .get("X-Forwarded-For")
      .flatMap(_.split(",").headOption.map(_.trim).filter(_.nonEmpty))
      .orElse(rh.headers.get("X-Real-IP").map(_.trim).filter(_.nonEmpty))
      .getOrElse(rh.remoteAddress)

  private def randomHex(numBytes: Int): String = {
    val bytes = new Array[Byte](numBytes)
    random.nextBytes(bytes)
    bytes.map("%02x".format(_)).mkString
  }
}

@Singleton
class CorrelationAndMetricsFilter @Inject() (
    metrics: MetricsRegistry
)(implicit val mat: Materializer, ec: ExecutionContext)
    extends Filter {

  // Dedicated "access" logger routed exclusively to logs/access.log (additivity=false)
  private val accessLogger = LoggerFactory.getLogger("access")

  override def apply(next: RequestHeader => Future[Result])(rh: RequestHeader): Future[Result] = {
    val startNanos = System.nanoTime()
    val requestId =
      rh.headers.get("X-Request-ID").filter(_.nonEmpty).getOrElse(UUID.randomUUID().toString)
    val traceId    = TraceContext.extractOrGenerateTraceId(rh)
    val spanId     = TraceContext.generateSpanId()
    val clientIp   = TraceContext.extractClientIp(rh)
    val userAgent  = rh.headers.get("User-Agent").getOrElse("-")
    val routeLabel = rh.attrs.get(Router.Attrs.HandlerDef).map(_.path).getOrElse("unmatched")

    MDC.put("clientIp", clientIp)
    MDC.put("requestId", requestId)
    MDC.put("traceId", traceId)
    MDC.put("spanId", spanId)

    val resultFuture = next(rh).map { res =>
      val elapsedNanos = System.nanoTime() - startNanos
      val elapsedSecs  = elapsedNanos / 1e9d
      val elapsedMs    = elapsedNanos / 1e6d

      MDC.put("clientIp", clientIp)
      MDC.put("requestId", requestId)
      MDC.put("traceId", traceId)
      MDC.put("spanId", spanId)

      accessLogger.info(
        f"""ip=$clientIp method=${rh.method} path="${rh.path}" route="$routeLabel" status=${res.header.status} durationMs=$elapsedMs%.2f userAgent="$userAgent""""
      )

      metrics.recordHttpRequest(rh.method, routeLabel, res.header.status, elapsedSecs)
      res.withHeaders(
        "X-Request-ID"              -> requestId,
        "X-Trace-Id"                -> traceId,
        "X-Span-Id"                 -> spanId,
        "traceparent"               -> s"00-$traceId-$spanId-01",
        "X-Content-Type-Options"    -> "nosniff",
        "X-Frame-Options"           -> "DENY",
        "Referrer-Policy"           -> "strict-origin-when-cross-origin",
        "Strict-Transport-Security" -> "max-age=31536000; includeSubDomains"
      )
    }

    resultFuture.onComplete { _ =>
      MDC.remove("clientIp")
      MDC.remove("requestId")
      MDC.remove("traceId")
      MDC.remove("spanId")
    }
    resultFuture
  }
}

@Singleton
class PlatformFilters @Inject() (
    allowedHostsFilter: AllowedHostsFilter,
    corsFilter: CORSFilter,
    correlationAndMetricsFilter: CorrelationAndMetricsFilter
) extends DefaultHttpFilters(allowedHostsFilter, corsFilter, correlationAndMetricsFilter)
