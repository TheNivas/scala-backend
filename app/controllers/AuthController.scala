package com.platform.controllers

import com.platform.actions.AuthenticatedAction
import com.platform.api.dto._
import com.platform.errors.{AppError, FieldError, ProblemDetailsErrorHandler}
import com.platform.filters.TraceContext
import com.platform.infrastructure.execution.BlockingExecutionContext
import com.platform.infrastructure.redis.{RateLimitPolicy, RedisRateLimiter, RedisSessionService}
import com.platform.repositories.contracts.{RefreshRotationResult, UserRepository}
import com.platform.security.jwt.JwtService
import com.platform.security.passwords.PasswordHasher
import play.api.Configuration
import play.api.libs.json.{JsValue, Json}
import play.api.mvc.{AbstractController, Action, AnyContent, ControllerComponents}

import java.time.Instant
import java.util.UUID
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class AuthController @Inject() (
    cc: ControllerComponents,
    authAction: AuthenticatedAction,
    userRepository: UserRepository,
    jwtService: JwtService,
    passwordHasher: PasswordHasher,
    rateLimiter: RedisRateLimiter,
    sessionService: RedisSessionService,
    errorHandler: ProblemDetailsErrorHandler,
    config: Configuration,
    blockingEc: BlockingExecutionContext
)(implicit ec: ExecutionContext)
    extends AbstractController(cc) {

  private val loginPolicy =
    RateLimitPolicy("auth_login", capacity = 10, refillPerSecond = 0.2, failClosed = true)
  private val accessTtlSecs  = config.get[Long]("platform.jwt.accessTtlSeconds")
  private val refreshTtlSecs = config.get[Long]("platform.jwt.refreshTtlSeconds")

  def register: Action[JsValue] = Action.async(parse.json) { implicit req =>
    rateLimiter.check(TraceContext.extractClientIp(req), loginPolicy).flatMap { decision =>
      if (!decision.allowed) {
        Future.successful(
          errorHandler.toResult(
            AppError
              .RateLimitExceeded("Registration rate limit exceeded", decision.retryAfterSeconds),
            req
          )
        )
      } else {
        req.body
          .validate[RegisterRequest]
          .fold(
            errors => Future.successful(errorHandler.fromJsonErrors(errors, req)),
            payload =>
              if (!payload.email.contains("@") || payload.password.length < 12) {
                Future.successful(
                  errorHandler.toResult(
                    AppError.ValidationError(
                      "Invalid email or weak password",
                      Seq(FieldError("password", "Password must be at least 12 characters"))
                    ),
                    req
                  )
                )
              } else {
                Future(passwordHasher.hashPassword(payload.password))(blockingEc).flatMap { hash =>
                  userRepository.createUser(payload.email, hash).map {
                    case Left(msg) => errorHandler.toResult(AppError.Conflict(msg), req)
                    case Right(user) =>
                      Created(Json.toJson(RegisterResponse(user.id.toString, user.email)))
                  }
                }
              }
          )
      }
    }
  }

  def login: Action[JsValue] = Action.async(parse.json) { implicit req =>
    val clientIp  = TraceContext.extractClientIp(req)
    val userAgent = req.headers.get("User-Agent").getOrElse("unknown")

    rateLimiter.check(clientIp, loginPolicy).flatMap { decision =>
      if (!decision.allowed) {
        Future.successful(
          errorHandler.toResult(
            AppError.RateLimitExceeded("Login rate limit exceeded", decision.retryAfterSeconds),
            req
          )
        )
      } else {
        req.body
          .validate[LoginRequest]
          .fold(
            errors => Future.successful(errorHandler.fromJsonErrors(errors, req)),
            payload =>
              userRepository.findByEmail(payload.email).flatMap {
                case None =>
                  Future.successful(
                    errorHandler.toResult(AppError.Unauthorized("Invalid credentials"), req)
                  )
                case Some(user) if !user.isActive || user.passwordHash.isEmpty =>
                  Future.successful(
                    errorHandler.toResult(AppError.Unauthorized("Invalid credentials"), req)
                  )
                case Some(user) =>
                  Future(passwordHasher.verifyPassword(payload.password, user.passwordHash.get))(
                    blockingEc
                  ).flatMap {
                    case false =>
                      Future.successful(
                        errorHandler.toResult(AppError.Unauthorized("Invalid credentials"), req)
                      )
                    case true =>
                      val opaqueRefresh = passwordHasher.generateOpaqueToken(32)
                      val refreshHash   = passwordHasher.sha256Hex(opaqueRefresh)
                      val familyId      = UUID.randomUUID()
                      val sessionId     = UUID.randomUUID()
                      val refreshExp    = Instant.now().plusSeconds(refreshTtlSecs)
                      for {
                        (roles, perms) <- userRepository.getRolesAndPermissions(user.id)
                        _ <- userRepository
                          .storeRefreshToken(user.id, familyId, refreshHash, refreshExp)
                        evictedFamilies <- sessionService
                          .createSession(sessionId, user.id, familyId, clientIp, userAgent)
                        _ <- Future
                          .traverse(evictedFamilies)(userRepository.revokeRefreshTokenFamily)
                        accessToken = jwtService.issueAccessToken(
                          user.id,
                          user.email,
                          roles,
                          perms,
                          sessionId = Some(sessionId)
                        )
                      } yield Ok(
                        Json.toJson(
                          TokenResponse("Bearer", accessToken, opaqueRefresh, accessTtlSecs)
                        )
                      )
                  }
              }
          )
      }
    }
  }

  def refresh: Action[JsValue] = Action.async(parse.json) { implicit req =>
    rateLimiter.check(TraceContext.extractClientIp(req), loginPolicy).flatMap { decision =>
      if (!decision.allowed) {
        Future.successful(
          errorHandler.toResult(
            AppError.RateLimitExceeded("Refresh rate limit exceeded", decision.retryAfterSeconds),
            req
          )
        )
      } else {
        req.body
          .validate[RefreshRequest]
          .fold(
            errors => Future.successful(errorHandler.fromJsonErrors(errors, req)),
            payload => {
              val oldHash      = passwordHasher.sha256Hex(payload.refreshToken)
              val newOpaque    = passwordHasher.generateOpaqueToken(32)
              val newHash      = passwordHasher.sha256Hex(newOpaque)
              val newExpiresAt = Instant.now().plusSeconds(refreshTtlSecs)
              userRepository.rotateRefreshToken(oldHash, newHash, newExpiresAt).map {
                case RefreshRotationResult.Rotated(user, roles, perms, _) =>
                  val accessToken = jwtService.issueAccessToken(user.id, user.email, roles, perms)
                  Ok(Json.toJson(TokenResponse("Bearer", accessToken, newOpaque, accessTtlSecs)))
                case RefreshRotationResult.TokenReuseDetected =>
                  errorHandler.toResult(
                    AppError.Unauthorized("Refresh token reuse detected; token family revoked"),
                    req
                  )
                case RefreshRotationResult.InvalidOrExpired =>
                  errorHandler
                    .toResult(AppError.Unauthorized("Invalid or expired refresh token"), req)
              }
            }
          )
      }
    }
  }

  /** Lists all active device sessions for the authenticated user from Redis. */
  def listSessions: Action[AnyContent] = authAction.async { req =>
    sessionService.listSessions(req.principal.userId).map { sessions =>
      val dtos = sessions.map { s =>
        SessionResponse(
          sessionId = s.sessionId.toString,
          clientIp = s.clientIp,
          userAgent = s.userAgent,
          createdAt = s.createdAt.toString,
          lastSeenAt = s.lastSeenAt.toString,
          current = req.principal.sessionId.contains(s.sessionId)
        )
      }
      Ok(Json.toJson(SessionsListResponse(dtos)))
    }
  }

  /** Revokes a specific device session in Redis and its refresh-token family in PostgreSQL. */
  def revokeSession(sessionId: UUID): Action[AnyContent] = authAction.async { implicit req =>
    sessionService.revokeSession(req.principal.userId, sessionId).flatMap {
      case None =>
        Future.successful(
          errorHandler.toResult(AppError.NotFound(s"Session $sessionId not found"), req)
        )
      case Some(familyId) =>
        userRepository.revokeRefreshTokenFamily(familyId).map(_ => NoContent)
    }
  }

  /** Single-device logout: revokes only the current session, its refresh family, and its JWT jti.
    */
  def logout: Action[AnyContent] = authAction.async { req =>
    val revokeJtiF =
      req.principal.jti.map(j => sessionService.revokeJti(j, accessTtlSecs)).getOrElse(Future.unit)
    val revokeSessionF = req.principal.sessionId match {
      case Some(sid) =>
        sessionService.revokeSession(req.principal.userId, sid).flatMap {
          case Some(familyId) => userRepository.revokeRefreshTokenFamily(familyId).map(_ => ())
          case None           => Future.unit
        }
      case None =>
        userRepository.revokeAllRefreshTokensForUser(req.principal.userId).map(_ => ())
    }
    for {
      _ <- revokeJtiF
      _ <- revokeSessionF
    } yield NoContent
  }

  /** Logout everywhere: revokes all Redis sessions, all PG refresh tokens, and the current JWT jti.
    */
  def logoutAll: Action[AnyContent] = authAction.async { req =>
    val revokeJtiF =
      req.principal.jti.map(j => sessionService.revokeJti(j, accessTtlSecs)).getOrElse(Future.unit)
    for {
      _ <- revokeJtiF
      _ <- sessionService.revokeAllSessions(req.principal.userId)
      _ <- userRepository.revokeAllRefreshTokensForUser(req.principal.userId)
    } yield NoContent
  }

  def me: Action[AnyContent] = authAction { req =>
    Ok(
      Json.toJson(
        PrincipalResponse(
          userId = req.principal.userId.toString,
          email = req.principal.email,
          roles = req.principal.roles,
          permissions = req.principal.permissions
        )
      )
    )
  }
}
