package com.platform.controllers

import com.platform.actions.{AuthenticatedAction, AuthorizationAction}
import com.platform.api.dto.{AssignRoleRequest, AssignRoleResponse, RolesListResponse}
import com.platform.domain.security.Privilege
import com.platform.errors.ProblemDetailsErrorHandler
import com.platform.repositories.contracts.UserRepository
import play.api.libs.json.{JsValue, Json}
import play.api.mvc.{AbstractController, Action, AnyContent, ControllerComponents}

import java.util.UUID
import javax.inject.{Inject, Singleton}
import scala.concurrent.{ExecutionContext, Future}

@Singleton
class AdminRbacController @Inject() (
    cc: ControllerComponents,
    authAction: AuthenticatedAction,
    permissionAction: AuthorizationAction,
    userRepository: UserRepository,
    errorHandler: ProblemDetailsErrorHandler
)(implicit ec: ExecutionContext)
    extends AbstractController(cc) {

  private val rbacProtected =
    authAction andThen permissionAction.checkUserPermission(Seq(Privilege.RbacManage))

  def listRoles: Action[AnyContent] = rbacProtected.async {
    userRepository.listRoles().map(roles => Ok(Json.toJson(RolesListResponse(roles))))
  }

  def assignRole(userId: UUID): Action[JsValue] = rbacProtected.async(parse.json) { implicit req =>
    req.body
      .validate[AssignRoleRequest]
      .fold(
        errors => Future.successful(errorHandler.fromJsonErrors(errors, req)),
        payload =>
          userRepository.assignRole(req.principal.userId, userId, payload.roleName).map { _ =>
            Ok(Json.toJson(AssignRoleResponse(userId.toString, payload.roleName, "assigned")))
          }
      )
  }

  def revokeRole(userId: UUID, roleName: String): Action[AnyContent] = rbacProtected.async { req =>
    userRepository.revokeRole(req.principal.userId, userId, roleName).map(_ => NoContent)
  }
}
