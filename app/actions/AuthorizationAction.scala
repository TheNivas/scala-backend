package com.platform.actions

import com.platform.domain.security.Privilege
import com.platform.errors.{AppError, ProblemDetailsErrorHandler}
import play.api.mvc.{ActionFilter, Result}

import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

/**
 * Composable Play ActionFilter for declarative Privilege-based authorization.
 *
 * Usage:
 *   (authAction andThen permissionAction.checkUserPermission(Seq(Privilege.JobsSubmit)))
 *     .async(parse.json) { implicit request =>
 *       request.body.validate[SubmitJobRequest].fold(...)
 *     }
 */
@Singleton
class AuthorizationAction @Inject() (
  errorHandler: ProblemDetailsErrorHandler
)(implicit ec: ExecutionContext) {

  /** Requires the principal to hold ALL specified privileges. */
  def checkUserPermission(requiredPrivileges: Seq[Privilege]): ActionFilter[AuthenticatedRequest] =
    new ActionFilter[AuthenticatedRequest] {
      override protected def executionContext: ExecutionContext = ec

      override protected def filter[A](request: AuthenticatedRequest[A]): Future[Option[Result]] = {
        val missing = requiredPrivileges.filterNot(p => request.principal.hasPermission(p.code))
        if (missing.isEmpty) Future.successful(None)
        else {
          val msg = s"Missing required privileges: [${missing.map(_.code).mkString(", ")}]"
          Future.successful(Some(errorHandler.toResult(AppError.Forbidden(msg), request)))
        }
      }
    }

  /** Requires the principal to hold AT LEAST ONE of the specified privileges. */
  def checkAnyPermission(allowedPrivileges: Seq[Privilege]): ActionFilter[AuthenticatedRequest] =
    new ActionFilter[AuthenticatedRequest] {
      override protected def executionContext: ExecutionContext = ec

      override protected def filter[A](request: AuthenticatedRequest[A]): Future[Option[Result]] = {
        val allowed = allowedPrivileges.exists(p => request.principal.hasPermission(p.code))
        if (allowed) Future.successful(None)
        else {
          val msg = s"Requires one of privileges: [${allowedPrivileges.map(_.code).mkString(", ")}]"
          Future.successful(Some(errorHandler.toResult(AppError.Forbidden(msg), request)))
        }
      }
    }
}
