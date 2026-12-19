package com.platform.domain.security

sealed abstract class Privilege(val code: String)

object Privilege {
  case object JobsSubmit    extends Privilege("jobs:submit")
  case object JobsReadOwn   extends Privilege("jobs:read:own")
  case object JobsCancelOwn extends Privilege("jobs:cancel:own")
  case object JobsReadAny   extends Privilege("jobs:read:any")
  case object JobsManageAny extends Privilege("jobs:manage:any")
  case object RbacManage    extends Privilege("rbac:manage")

  val all: Seq[Privilege] = Seq(
    JobsSubmit,
    JobsReadOwn,
    JobsCancelOwn,
    JobsReadAny,
    JobsManageAny,
    RbacManage
  )

  def fromCode(code: String): Option[Privilege] =
    all.find(_.code == code)
}
