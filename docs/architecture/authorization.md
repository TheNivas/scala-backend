# Authorization (RBAC) Architecture

- **Static Role Catalog (`app/domain/security/Role.scala`):** Defines named roles (`user`, `operator`, `auditor`, `admin`) and their exact `Set[Privilege]` bundles in code. Privileges are resolved in memory via `Role.privilegeCodesFor(userRoles)` with zero DB joins on permissions tables.
- **Typed `Privilege` ADT (`app/domain/security/Privilege.scala`):** Eliminates raw string permission typos at compile time (`Privilege.JobsSubmit`, `JobsReadOwn`, `JobsCancelOwn`, `JobsReadAny`, `JobsManageAny`, `RbacManage`).
- **Privilege-Only Action Composition (`AuthorizationAction`):** Controllers check privileges only (never overlapping role checks):
  - `authAction andThen permissionAction.checkUserPermission(Seq(Privilege.RbacManage))`
  - `authAction andThen permissionAction.checkUserPermission(Seq(Privilege.JobsSubmit))`
  - `authAction andThen permissionAction.checkAnyPermission(Seq(Privilege.JobsReadOwn, Privilege.JobsReadAny))`
- **BOLA / IDOR Protection:**
  - `JobEntityActor` and `UploadController` verify `ownerId == principal.userId` unless the principal holds `*:any` privileges.
  - `JobController.submit` verifies via `UploadRepository.findByStorageKey` that the referenced `inputReference` exists, belongs to the caller (or `jobs:manage:any`), and has status `READY`.
- **Audit Trail:** Role assignments and revocations in `SlickUserRepository` atomically insert immutable rows into `audit_logs`.
