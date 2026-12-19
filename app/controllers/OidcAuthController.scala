package com.platform.controllers

import com.platform.api.dto.{OidcMeResponse, OidcStatusResponse}
import com.platform.errors.{AppError, ProblemDetailsErrorHandler}
import com.platform.security.oidc.OidcClient
import play.api.libs.json.Json
import play.api.mvc.{AbstractController, Action, AnyContent, ControllerComponents, DiscardingCookie}

import javax.inject.{Inject, Singleton}
import scala.concurrent.Future

@Singleton
class OidcAuthController @Inject() (
    cc: ControllerComponents,
    oidcClient: OidcClient,
    errorHandler: ProblemDetailsErrorHandler
) extends AbstractController(cc) {

  def login: Action[AnyContent] = Action {
    val authReq = oidcClient.buildAuthorizationRequest()
    Redirect(authReq.authorizationUrl)
  }

  def callback(code: Option[String], state: Option[String]): Action[AnyContent] = Action.async {
    implicit req =>
      (code, state) match {
        case (Some(_), Some(_)) =>
          Future.successful(Ok(Json.toJson(OidcStatusResponse("authenticated"))))
        case _ =>
          Future.successful(
            errorHandler.toResult(AppError.ValidationError("Missing OIDC code or state"), req)
          )
      }
  }

  def me: Action[AnyContent] = Action {
    Ok(Json.toJson(OidcMeResponse("oidc-session")))
  }

  def logout: Action[AnyContent] = Action {
    NoContent.discardingCookies(DiscardingCookie("PLATFORM_SID"))
  }
}
