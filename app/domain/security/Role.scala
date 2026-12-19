package com.platform.domain.security

/**
 * Static Role -> Privilege catalog.
 * Controllers authorize strictly against Privilege ADTs (never role names),
 * while roles act as named bundles of privileges resolved in memory.
 */
sealed abstract class Role(val name: String, val privileges: Set[Privilege])

object Role {
  case object User
      extends Role(
        name = "user",
        privileges = Set(
          Privilege.JobsSubmit,
          Privilege.JobsReadOwn,
          Privilege.JobsCancelOwn
        )
      )

  case object Operator
      extends Role(
        name = "operator",
        privileges = Set(
          Privilege.JobsSubmit,
          Privilege.JobsReadOwn,
          Privilege.JobsCancelOwn,
          Privilege.JobsReadAny,
          Privilege.JobsManageAny
        )
      )

  case object Auditor
      extends Role(
        name = "auditor",
        privileges = Set(
          Privilege.JobsReadAny
        )
      )

  case object Admin
      extends Role(
        name = "admin",
        privileges = Privilege.all.toSet
      )

  val all: Seq[Role] = Seq(User, Operator, Auditor, Admin)

  def fromName(name: String): Option[Role] =
    all.find(_.name.equalsIgnoreCase(name.trim))

  def privilegesFor(roleNames: Set[String]): Set[Privilege] =
    roleNames.flatMap(fromName).flatMap(_.privileges)

  def privilegeCodesFor(roleNames: Set[String]): Set[String] =
    privilegesFor(roleNames).map(_.code)
}
