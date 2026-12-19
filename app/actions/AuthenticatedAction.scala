package com.platform.actions

import com.platform.domain.users.AuthenticatedPrincipal
import com.platform.errors.{AppError, ProblemDetailsErrorHandler}
import com.platform.infrastructure.redis.RedisSessionService
import com.platform.security.jwt.JwtService
import play.api.mvc._

import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

final class AuthenticatedRequest[A](
    val principal: AuthenticatedPrincipal,
    request: Request[A]
) extends WrappedRequest[A](request)

@Singleton
class AuthenticatedAction @Inject() (
    val parser: BodyParsers.Default,
    jwtService: JwtService,
    sessionService: RedisSessionService,
    errorHandler: ProblemDetailsErrorHandler
)(implicit val executionContext: ExecutionContext)
    extends ActionBuilder[AuthenticatedRequest, AnyContent] {

  override def invokeBlock[A](
      request: Request[A],
      block: AuthenticatedRequest[A] => Future[Result]
  ): Future[Result] = {
    val bearerOpt = request.headers
      .get("Authorization")
      .filter(_.startsWith("Bearer "))
      .map(_.stripPrefix("Bearer ").trim)

    bearerOpt match {
      case None =>
        Future.successful(
          errorHandler.toResult(AppError.Unauthorized("Missing Bearer token"), request)
        )
      case Some(token) =>
        jwtService.validateAccessToken(token) match {
          case Left(err) =>
            Future.successful(errorHandler.toResult(err, request))
          case Right(claims) =>
            val revokedF =
              claims.jti.map(sessionService.isJtiRevoked).getOrElse(Future.successful(false))
            revokedF.flatMap {
              case true =>
                Future.successful(
                  errorHandler.toResult(AppError.Unauthorized("Session has been revoked"), request)
                )
              case false =>
                val principal = AuthenticatedPrincipal(
                  userId = claims.subject,
                  email = claims.email,
                  roles = claims.roles,
                  permissions = claims.permissions,
                  authMethod = "jwt",
                  sessionId = claims.sessionId,
                  jti = claims.jti
                )
                block(new AuthenticatedRequest(principal, request))
            }
        }
    }
  }
}
