# Principal Engineer Code Review & Optimization Audit — `scala-backend-platform` (v10)

## Summary of Critical Bugs & Performance Optimizations Resolved

| # | Severity | Component | Finding | Fix Applied |
|---|---|---|---|---|
| 1 | **Critical** | `AuthController` / `AdminRbacController` | Registration, login, refresh rotation, and RBAC were initially stubs. | Wired `SlickUserRepository` (Lifted Embedding + `SELECT ... FOR UPDATE` rotation + committed family revocation on reuse + `audit_logs`). |
| 2 | **Critical** | `SlickJobRepository.insertImportedBatch` | Executed 500 individual `sqlu` inserts per batch inside `DBIO.sequence`. | Replaced with a single `SimpleDBIO` JDBC `addBatch()` + `executeBatch()` transaction (`ON CONFLICT DO NOTHING`), cutting round-trips by 500×. |
| 3 | **Critical** | `JobController.submit` | Accepted arbitrary `inputReference` strings without checking ownership or upload readiness. | Added `UploadRepository.findByStorageKey` validation requiring caller ownership (or `jobs:manage:any`) and `status == READY`. |
| 4 | **Critical** | `PlatformModule` / `JobPollerActor` | Poller was not eagerly started, hardcoded `FileIO.fromPath`, and could over-claim under concurrent ticks. | Bound `JobWorkerLifecycle` as eager singleton, switched reads to `ObjectStorageService.openSource`, and added `inFlightClaims` concurrency accounting. |
| 5 | **High** | `JobSupervisionActor` / `JobEntityActor` | Two-hop `GetChild` + `ask` had a passivation race if child stopped between calls. | Added atomic `ForwardToJob` (`getOrSpawn(...).forward(cmd)`) inside `JobSupervisionActor`, eliminating the race and saving one `ask` hop. |
| 6 | **High** | `JobStreamPipeline` | `mapAsync(parallelism)` contended on the same `background_jobs` row lock during `updateProgress`. | Split parallel batch writes (`mapAsync(parallelism)`) from serialized progress persistence (`mapAsync(1)`). |
| 7 | **High** | `SlickUserRepository.getRolesAndPermissions` | Ran two sequential DB queries for roles and permissions. | Consolidated into a single `LEFT JOIN` query. |
| 8 | **High** | `PlatformFilters` / `BlockingExecutionContext` | SLF4J MDC (`traceId`/`spanId`) was lost across async `Future` and blocking threads. | Added W3C `TraceContext`, `spanId` in `logback.xml`, `MdcPropagatingExecutionContext`, and MDC propagation in `BlockingExecutionContext`. |
| 9 | **High** | Controllers & Routes | Ad-hoc `Json.obj(...)`, string permission checks, and unvalidated `asOpt`. | Added typed `ApiDtos`, `Privilege` ADT, `AuthorizationAction.checkUserPermission`, `.async(parse.json)` + `validate[T].fold`, and Play-Swagger `###` YAML route blocks. |
| 10 | **High** | Local Compile Verification | `PlatformSlickTables.profile` visibility error, missing `context.dispatcher` in `TaskWorkerActor`, and string-escape bug in `JobStreamPipeline`. | Fixed all three (`protected val profile`, `import context.dispatcher`, Play `Json.obj`). |
