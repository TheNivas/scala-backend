package com.platform.domain.users

import java.time.Instant
import java.util.UUID

final case class User(
    id: UUID,
    email: String,
    passwordHash: Option[String],
    oidcIssuer: Option[String],
    oidcSubject: Option[String],
    emailVerified: Boolean,
    isActive: Boolean,
    createdAt: Instant,
    updatedAt: Instant
)

final case class AuthenticatedPrincipal(
    userId: UUID,
    email: String,
    roles: Set[String],
    permissions: Set[String],
    authMethod: String,
    sessionId: Option[UUID] = None,
    jti: Option[String] = None
) {
  def hasPermission(permission: String): Boolean = permissions.contains(permission)
}
