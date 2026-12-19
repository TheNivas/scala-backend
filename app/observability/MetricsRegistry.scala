package com.platform.observability

import io.prometheus.client.{CollectorRegistry, Counter, Gauge, Histogram}
import io.prometheus.client.exporter.common.TextFormat
import io.prometheus.client.hotspot.DefaultExports

import java.io.StringWriter
import javax.inject.Singleton

@Singleton
class MetricsRegistry {
  val registry: CollectorRegistry = new CollectorRegistry(true)
  DefaultExports.register(registry)

  private val httpRequestsTotal = Counter
    .build()
    .name("platform_http_requests_total")
    .help("Total HTTP requests by method, route template, and status class")
    .labelNames("method", "route", "status_class")
    .register(registry)

  private val httpRequestDuration = Histogram
    .build()
    .name("platform_http_request_duration_seconds")
    .help("HTTP request latency in seconds")
    .labelNames("method", "route")
    .buckets(0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0, 2.5, 5.0)
    .register(registry)

  private val rateLimitDecisions = Counter
    .build()
    .name("platform_rate_limit_decisions_total")
    .help("Rate limit decisions by policy and outcome")
    .labelNames("policy", "outcome")
    .register(registry)

  private val redisErrors = Counter
    .build()
    .name("platform_redis_errors_total")
    .help("Total Redis dependency errors")
    .register(registry)

  private val jobsCompleted = Counter
    .build()
    .name("platform_jobs_completed_total")
    .help("Total background jobs completed by final status")
    .labelNames("status")
    .register(registry)

  private val recordsProcessed = Counter
    .build()
    .name("platform_job_records_processed_total")
    .help("Total background job records processed")
    .labelNames("outcome")
    .register(registry)

  private val activeJobsGauge = Gauge
    .build()
    .name("platform_active_jobs")
    .help("Currently executing background jobs on this node")
    .register(registry)

  def recordHttpRequest(
      method: String,
      route: String,
      statusCode: Int,
      durationSeconds: Double
  ): Unit = {
    val statusClass = s"${statusCode / 100}xx"
    httpRequestsTotal.labels(method, route, statusClass).inc()
    httpRequestDuration.labels(method, route).observe(durationSeconds)
  }

  def recordRateLimitAllowed(policy: String): Unit =
    rateLimitDecisions.labels(policy, "allowed").inc()
  def recordRateLimitRejected(policy: String): Unit =
    rateLimitDecisions.labels(policy, "rejected").inc()
  def recordRedisError(): Unit                = redisErrors.inc()
  def recordJobTerminal(status: String): Unit = jobsCompleted.labels(status).inc()
  def recordRecords(succeeded: Long, failed: Long): Unit = {
    if (succeeded > 0) recordsProcessed.labels("success").inc(succeeded.toDouble)
    if (failed > 0) recordsProcessed.labels("failed").inc(failed.toDouble)
  }
  def incActiveJobs(): Unit = activeJobsGauge.inc()
  def decActiveJobs(): Unit = activeJobsGauge.dec()

  def renderPrometheusText(): String = {
    val writer = new StringWriter()
    TextFormat.write004(writer, registry.metricFamilySamples())
    writer.toString
  }
}
