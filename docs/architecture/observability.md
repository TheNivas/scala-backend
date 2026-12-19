# Observability Architecture

## 3-Tier Structured Logging (`conf/logback.xml`)
1. **Access Log (`logs/access.log`):** Dedicated `access` logger (`additivity="false"`) written by `CorrelationAndMetricsFilter` on every HTTP request with `clientIp` (`X-Forwarded-For` / `X-Real-IP` / `remoteAddress`), HTTP `method`, `path`, `route`, `status`, `durationMs`, `userAgent`, `requestId`, `traceId`, and `spanId`.
2. **Application Log (`logs/application.log` + stdout JSON):** All non-access application and framework logs (`com.platform.*`, `play`, `slick`).
3. **Error Log (`logs/error.log`):** Filtered at `ERROR` threshold (`ThresholdFilter`) with 30-day retention for fast alerting and incident triage.

## W3C Distributed Trace Context & Async MDC Propagation
- `TraceContext` parses incoming `traceparent` (`00-<32-hex-traceId>-<16-hex-parentSpanId>-<flags>`) or `X-Trace-Id`, generates a 32-hex `traceId` if absent, generates a fresh 16-hex `spanId` per request, and echoes `X-Request-ID`, `X-Trace-Id`, `X-Span-Id`, and `traceparent` on every response.
- `MdcPropagatingExecutionContext` and `BlockingExecutionContext` snapshot and restore SLF4J `MDC` across async `Future` and blocking threads.
- **Metrics (`/metrics`):** Prometheus counters, gauges, and histograms using low-cardinality Play route templates, plus JVM hotspot metrics.
