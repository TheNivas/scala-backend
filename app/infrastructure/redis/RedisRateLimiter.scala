package com.platform.infrastructure.redis

import com.platform.observability.MetricsRegistry
import io.lettuce.core.{RedisClient, RedisURI, ScriptOutputType}
import io.lettuce.core.api.StatefulRedisConnection
import org.slf4j.LoggerFactory
import play.api.Configuration
import play.api.inject.ApplicationLifecycle

import javax.inject.{Inject, Singleton}
import scala.jdk.FutureConverters._
import scala.concurrent.{ExecutionContext, Future}
import scala.util.control.NonFatal

final case class RateLimitPolicy(
    bucketKeyPrefix: String,
    capacity: Int,
    refillPerSecond: Double,
    cost: Int = 1,
    failClosed: Boolean = true
)

final case class RateLimitDecision(
    allowed: Boolean,
    remaining: Long,
    retryAfterSeconds: Long
)

@Singleton
class RedisRateLimiter @Inject() (
    config: Configuration,
    metrics: MetricsRegistry,
    lifecycle: ApplicationLifecycle
)(implicit ec: ExecutionContext) {
  private val logger = LoggerFactory.getLogger(getClass)

  private val host     = config.get[String]("platform.redis.host")
  private val port     = config.get[Int]("platform.redis.port")
  private val password = config.getOptional[String]("platform.redis.password").filter(_.nonEmpty)

  private val redisUri: RedisURI = {
    val builder = RedisURI.builder().withHost(host).withPort(port)
    password.foreach(p => builder.withPassword(p.toCharArray))
    builder.build()
  }

  private lazy val client: RedisClient = RedisClient.create(redisUri)
  private lazy val connection: StatefulRedisConnection[String, String] = client.connect()

  lifecycle.addStopHook { () =>
    Future {
      try connection.close()
      catch { case NonFatal(_) => () }
      try client.shutdown()
      catch { case NonFatal(_) => () }
    }
  }

  /** Atomic token-bucket Lua script executed inside Redis using Redis server TIME. */
  private val TokenBucketLua: String =
    """
      |local key = KEYS[1]
      |local capacity = tonumber(ARGV[1])
      |local refill_rate = tonumber(ARGV[2])
      |local cost = tonumber(ARGV[3])
      |local now_parts = redis.call('TIME')
      |local now_sec = tonumber(now_parts[1]) + (tonumber(now_parts[2]) / 1000000.0)
      |
      |local state = redis.call('HMGET', key, 'tokens', 'ts')
      |local tokens = tonumber(state[1])
      |local last_ts = tonumber(state[2])
      |
      |if tokens == nil then
      |  tokens = capacity
      |  last_ts = now_sec
      |else
      |  local elapsed = math.max(0, now_sec - last_ts)
      |  tokens = math.min(capacity, tokens + (elapsed * refill_rate))
      |  last_ts = now_sec
      |end
      |
      |local allowed = 0
      |local retry_after = 0
      |if tokens >= cost then
      |  tokens = tokens - cost
      |  allowed = 1
      |else
      |  retry_after = math.ceil((cost - tokens) / refill_rate)
      |end
      |
      |local ttl = math.max(60, math.ceil(capacity / refill_rate) * 2)
      |redis.call('HSET', key, 'tokens', tokens, 'ts', last_ts)
      |redis.call('EXPIRE', key, ttl)
      |return {allowed, math.floor(tokens), retry_after}
      |""".stripMargin

  def check(subjectKey: String, policy: RateLimitPolicy): Future[RateLimitDecision] = {
    val redisKey = s"rl:${policy.bucketKeyPrefix}:$subjectKey"
    val args =
      Array(policy.capacity.toString, policy.refillPerSecond.toString, policy.cost.toString)

    try
      connection
        .async()
        .eval[java.util.List[Long]](
          TokenBucketLua,
          ScriptOutputType.MULTI,
          Array(redisKey),
          args: _*
        )
        .asScala
        .map { res =>
          val allowed    = res.get(0) == 1L
          val remaining  = res.get(1)
          val retryAfter = res.get(2)
          if (allowed) metrics.recordRateLimitAllowed(policy.bucketKeyPrefix)
          else metrics.recordRateLimitRejected(policy.bucketKeyPrefix)
          RateLimitDecision(allowed, remaining, retryAfter)
        }
        .recover { case NonFatal(ex) =>
          logger.error(
            s"Redis rate limiter failure for policy=${policy.bucketKeyPrefix}: ${ex.getMessage}"
          )
          metrics.recordRedisError()
          if (policy.failClosed)
            RateLimitDecision(allowed = false, remaining = 0, retryAfterSeconds = 5)
          else
            RateLimitDecision(
              allowed = true,
              remaining = policy.capacity.toLong,
              retryAfterSeconds = 0
            )
        }
    catch {
      case NonFatal(ex) =>
        logger.error(s"Redis connection unavailable: ${ex.getMessage}")
        metrics.recordRedisError()
        val decision =
          if (policy.failClosed)
            RateLimitDecision(allowed = false, remaining = 0, retryAfterSeconds = 5)
          else
            RateLimitDecision(
              allowed = true,
              remaining = policy.capacity.toLong,
              retryAfterSeconds = 0
            )
        Future.successful(decision)
    }
  }

  def ping(): Future[Boolean] =
    try
      connection.async().ping().asScala.map(_ == "PONG").recover { case NonFatal(_) => false }
    catch {
      case NonFatal(_) => Future.successful(false)
    }
}
