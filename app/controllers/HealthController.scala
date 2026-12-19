package com.platform.controllers

import com.platform.api.dto.{HealthResponse, ReadinessResponse}
import com.platform.infrastructure.redis.RedisRateLimiter
import com.platform.repositories.contracts.JobRepository
import play.api.libs.json.Json
import play.api.mvc.{AbstractController, Action, AnyContent, ControllerComponents}

import javax.inject.{Inject, Singleton}
import scala.concurrent.ExecutionContext

@Singleton
class HealthController @Inject() (
    cc: ControllerComponents,
    jobRepository: JobRepository,
    redisRateLimiter: RedisRateLimiter
)(implicit ec: ExecutionContext)
    extends AbstractController(cc) {

  def health: Action[AnyContent] = Action {
    Ok(Json.toJson(HealthResponse("UP")))
  }

  def ready: Action[AnyContent] = Action.async {
    val dbF    = jobRepository.healthCheck()
    val redisF = redisRateLimiter.ping()
    for {
      dbOk    <- dbF
      redisOk <- redisF
    } yield {
      val dbStatus    = if (dbOk) "UP" else "DOWN"
      val redisStatus = if (redisOk) "UP" else "DOWN"
      if (dbOk && redisOk) Ok(Json.toJson(ReadinessResponse("READY", dbStatus, redisStatus)))
      else ServiceUnavailable(Json.toJson(ReadinessResponse("NOT_READY", dbStatus, redisStatus)))
    }
  }
}
