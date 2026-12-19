package com.platform.infrastructure.redis

import io.lettuce.core.{RedisClient, RedisURI, ScriptOutputType}
import io.lettuce.core.api.StatefulRedisConnection
import org.slf4j.LoggerFactory
import play.api.Configuration
import play.api.inject.ApplicationLifecycle

import java.time.Instant
import java.util.UUID
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}
import scala.jdk.CollectionConverters._
import scala.jdk.FutureConverters._
import scala.util.control.NonFatal

final case class UserSessionInfo(
    sessionId: UUID,
    userId: UUID,
    familyId: UUID,
    clientIp: String,
    userAgent: String,
    createdAt: Instant,
    lastSeenAt: Instant
)

/** Redis-backed multi-session manager using Lettuce async commands:
  *   - Hash `session:{sessionId}` -> session metadata + TTL
  *   - ZSET `user:sessions:{userId}` -> active sessionIds ordered by lastSeenAt (for listing &
  *     max-device cap)
  *   - String `jwt:revoked:{jti}` -> instant JWT revocation list with TTL = remaining access token
  *     lifetime
  */
@Singleton
class RedisSessionService @Inject() (
    config: Configuration,
    lifecycle: ApplicationLifecycle
)(implicit ec: ExecutionContext) {

  private val logger = LoggerFactory.getLogger(getClass)

  private val host       = config.get[String]("platform.redis.host")
  private val port       = config.get[Int]("platform.redis.port")
  private val password   = config.getOptional[String]("platform.redis.password").filter(_.nonEmpty)
  private val maxPerUser = config.getOptional[Int]("platform.sessions.maxPerUser").getOrElse(5)
  private val sessionTtlSecs =
    config.getOptional[Long]("platform.sessions.ttlSeconds").getOrElse(604800L)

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

  /** Atomic Lua script: creates session Hash, adds sessionId to user ZSET, sets TTL, and evicts
    * oldest sessions if ZCARD > maxPerUser, returning evicted familyIds.
    */
  private val CreateSessionLua: String =
    """
      |local sessionKey = KEYS[1]
      |local userSetKey = KEYS[2]
      |local sessionId  = ARGV[1]
      |local userId     = ARGV[2]
      |local familyId   = ARGV[3]
      |local clientIp   = ARGV[4]
      |local userAgent  = ARGV[5]
      |local nowMs      = tonumber(ARGV[6])
      |local ttlSecs    = tonumber(ARGV[7])
      |local maxSess    = tonumber(ARGV[8])
      |
      |redis.call('HSET', sessionKey,
      |  'sessionId', sessionId,
      |  'userId', userId,
      |  'familyId', familyId,
      |  'clientIp', clientIp,
      |  'userAgent', userAgent,
      |  'createdAt', tostring(nowMs),
      |  'lastSeenAt', tostring(nowMs)
      |)
      |redis.call('EXPIRE', sessionKey, ttlSecs)
      |redis.call('ZADD', userSetKey, nowMs, sessionId)
      |redis.call('EXPIRE', userSetKey, ttlSecs)
      |
      |local evictedFamilies = {}
      |local count = redis.call('ZCARD', userSetKey)
      |if count > maxSess then
      |  local excess = count - maxSess
      |  local oldest = redis.call('ZRANGE', userSetKey, 0, excess - 1)
      |  for _, oldSid in ipairs(oldest) do
      |    local oldKey = 'session:' .. oldSid
      |    local oldFam = redis.call('HGET', oldKey, 'familyId')
      |    if oldFam then table.insert(evictedFamilies, oldFam) end
      |    redis.call('DEL', oldKey)
      |    redis.call('ZREM', userSetKey, oldSid)
      |  end
      |end
      |return evictedFamilies
      |""".stripMargin

  private def sessionKey(sessionId: UUID): String = s"session:${sessionId.toString}"
  private def userSetKey(userId: UUID): String    = s"user:sessions:${userId.toString}"
  private def revokedJtiKey(jti: String): String  = s"jwt:revoked:$jti"

  /** Creates a Redis session and returns any evicted oldest familyIds (if maxPerUser exceeded). */
  def createSession(
      sessionId: UUID,
      userId: UUID,
      familyId: UUID,
      clientIp: String,
      userAgent: String
  ): Future[Seq[UUID]] = {
    val nowMs = Instant.now().toEpochMilli.toString
    val keys  = Array(sessionKey(sessionId), userSetKey(userId))
    val args = Array(
      sessionId.toString,
      userId.toString,
      familyId.toString,
      clientIp,
      userAgent.take(256),
      nowMs,
      sessionTtlSecs.toString,
      maxPerUser.toString
    )
    connection
      .async()
      .eval[java.util.List[String]](CreateSessionLua, ScriptOutputType.MULTI, keys, args: _*)
      .toCompletableFuture
      .asScala
      .map { list =>
        if (list == null) Seq.empty
        else list.asScala.flatMap(raw => scala.util.Try(UUID.fromString(raw)).toOption).toSeq
      }
      .recover { case NonFatal(ex) =>
        logger.warn(s"Redis createSession degraded for userId=$userId: ${ex.getMessage}")
        Seq.empty
      }
  }

  def getSession(sessionId: UUID): Future[Option[UserSessionInfo]] =
    connection
      .async()
      .hgetall(sessionKey(sessionId))
      .toCompletableFuture
      .asScala
      .map { m =>
        if (m == null || m.isEmpty) None
        else parseSessionMap(m.asScala.toMap)
      }
      .recover { case NonFatal(ex) =>
        logger.warn(s"Redis getSession failed for sessionId=$sessionId: ${ex.getMessage}")
        None
      }

  def listSessions(userId: UUID): Future[Seq[UserSessionInfo]] = {
    val cmds = connection.async()
    cmds
      .zrevrange(userSetKey(userId), 0, -1)
      .toCompletableFuture
      .asScala
      .flatMap { ids =>
        val idList = if (ids == null) Seq.empty else ids.asScala.toSeq
        Future
          .traverse(idList) { sidStr =>
            cmds.hgetall(s"session:$sidStr").toCompletableFuture.asScala.flatMap { m =>
              if (m == null || m.isEmpty) {
                // Lazy cleanup of expired session ID from ZSET
                cmds.zrem(userSetKey(userId), sidStr).toCompletableFuture.asScala.map(_ => None)
              } else {
                Future.successful(parseSessionMap(m.asScala.toMap))
              }
            }
          }
          .map(_.flatten)
      }
      .recover { case NonFatal(ex) =>
        logger.warn(s"Redis listSessions failed for userId=$userId: ${ex.getMessage}")
        Seq.empty
      }
  }

  /** Deletes a single session from Redis and returns its familyId (if found) for PG revocation. */
  def revokeSession(userId: UUID, sessionId: UUID): Future[Option[UUID]] = {
    val cmds = connection.async()
    getSession(sessionId)
      .flatMap {
        case Some(info) if info.userId == userId =>
          for {
            _ <- cmds.del(sessionKey(sessionId)).toCompletableFuture.asScala
            _ <- cmds.zrem(userSetKey(userId), sessionId.toString).toCompletableFuture.asScala
          } yield Some(info.familyId)
        case _ =>
          Future.successful(None)
      }
      .recover { case NonFatal(ex) =>
        logger.warn(s"Redis revokeSession failed for sessionId=$sessionId: ${ex.getMessage}")
        None
      }
  }

  /** Deletes all sessions for a user from Redis. */
  def revokeAllSessions(userId: UUID): Future[Int] = {
    val cmds = connection.async()
    cmds
      .zrange(userSetKey(userId), 0, -1)
      .toCompletableFuture
      .asScala
      .flatMap { ids =>
        val idList = if (ids == null) Seq.empty else ids.asScala.toSeq
        val keys   = idList.map(sid => s"session:$sid") :+ userSetKey(userId)
        cmds.del(keys: _*).toCompletableFuture.asScala.map(_ => idList.size)
      }
      .recover { case NonFatal(ex) =>
        logger.warn(s"Redis revokeAllSessions failed for userId=$userId: ${ex.getMessage}")
        0
      }
  }

  def revokeJti(jti: String, ttlSeconds: Long): Future[Unit] = {
    val safeTtl = math.max(ttlSeconds, 1L)
    connection
      .async()
      .setex(revokedJtiKey(jti), safeTtl, "1")
      .toCompletableFuture
      .asScala
      .map(_ => ())
      .recover { case NonFatal(ex) =>
        logger.warn(s"Redis revokeJti failed for jti=$jti: ${ex.getMessage}")
      }
  }

  def isJtiRevoked(jti: String): Future[Boolean] =
    connection
      .async()
      .exists(revokedJtiKey(jti))
      .toCompletableFuture
      .asScala
      .map(_ > 0L)
      .recover { case NonFatal(_) => false }

  private def parseSessionMap(m: Map[String, String]): Option[UserSessionInfo] =
    for {
      sid <- m.get("sessionId").flatMap(s => scala.util.Try(UUID.fromString(s)).toOption)
      uid <- m.get("userId").flatMap(s => scala.util.Try(UUID.fromString(s)).toOption)
      fid <- m.get("familyId").flatMap(s => scala.util.Try(UUID.fromString(s)).toOption)
      ip  <- m.get("clientIp")
      ua  <- m.get("userAgent")
      created <- m
        .get("createdAt")
        .flatMap(s => scala.util.Try(Instant.ofEpochMilli(s.toLong)).toOption)
      seen <- m
        .get("lastSeenAt")
        .flatMap(s => scala.util.Try(Instant.ofEpochMilli(s.toLong)).toOption)
    } yield UserSessionInfo(sid, uid, fid, ip, ua, created, seen)
}
