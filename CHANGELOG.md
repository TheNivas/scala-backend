# Changelog

All notable changes to `scala-backend-platform` are documented in this file.

## [1.4.0] - 2026-12-19

### Added
- **3-Tier Logging (`conf/logback.xml` & `PlatformFilters.scala`):** Split logs into `logs/access.log` (dedicated `access` logger with `additivity="false"`, recording `clientIp`, method, path, status, duration, userAgent, `traceId`, `spanId`), `logs/application.log` (all other app logs), and `logs/error.log` (`ERROR`-only threshold).
- **Redis Multi-Session Management (`RedisSessionService`):** Lettuce + atomic Lua session creation with per-user max-device cap (`platform.sessions.maxPerUser = 5`), oldest-session eviction, `jwt:revoked:{jti}` instant revocation check in `AuthenticatedAction`, `GET /api/v1/auth/sessions`, `DELETE /api/v1/auth/sessions/:sessionId`, single-device `POST /api/v1/auth/logout`, and `POST /api/v1/auth/logout-all`.

## [1.3.1] - 2026-12-19

### Changed & Fixed
- **Static Role -> Privilege Catalog (`app/domain/security/Role.scala`):** Defined roles and their privilege bundles in code; `SlickUserRepository` resolves privileges in memory via `Role.privilegeCodesFor(roles)`.
- **Privilege-Only Authorization (`AuthorizationAction`):** Removed overlapping `requireRole` / `requireAnyRole` checks from `AdminRbacController` and `JobController`; controllers authorize strictly via `checkUserPermission` and `checkAnyPermission`.
- **Compile Fix (`SlickUserRepository.scala`):** Removed unused `Timestamp` import and broken lifted `filterOpt` query.

## [1.3.0] - 2026-12-19

### Added
- **Supervision Actor Layer (`JobSupervisionActor` & `JobEntityActor`):** Added entity-per-actor layer between `JobController` and `JobRepository` (`NormalActor` / `ReadOnlyActor`), bound via `AkkaGuiceSupport`, with 5-minute idle passivation (`ReceiveTimeout`) and atomic `ForwardToJob` routing (`child.forward(cmd)`) to eliminate passivation races.
- **Typed `Privilege` ADT & Declarative Authorization:** Added `com.platform.domain.security.Privilege` and `AuthorizationAction.checkUserPermission(Seq[Privilege])` / `requireRole` / `requireAnyRole`, refactored JSON endpoints to `.async(parse.json)` + `validate[T].fold(...)` with `ProblemDetailsErrorHandler.fromJsonErrors`.
- **Typed API DTOs (`app/api/dto/ApiDtos.scala`):** Replaced ad-hoc `Json.obj(...)` across all controllers with strongly typed request/response `case class` DTOs.
- **Play-Swagger `###` Route Contracts:** Added structured `###` YAML blocks (`summary`, `description`, `consumes`, `produces`, `parameters`, `responses` referencing `#/components/schemas/com.platform.api.dto.*`) to all 6 modular sub-routers (`health`, `auth`, `oidc`, `admin`, `jobs`, `uploads`).
- **W3C Trace Context & Async MDC Propagation:** Added `TraceContext` (`traceparent` / `X-Trace-Id` / `X-Span-Id`), `spanId` in `conf/logback.xml`, `MdcPropagatingExecutionContext`, and MDC propagation inside `BlockingExecutionContext`.

### Optimized & Fixed
- **500x Fewer DB Round-Trips (`SlickJobRepository.insertImportedBatch`):** Replaced per-row `sqlu` loops with a single `SimpleDBIO` JDBC `PreparedStatement.addBatch()` + `executeBatch()` transaction (`ON CONFLICT DO NOTHING`).
- **Eliminated Row-Lock Contention (`JobStreamPipeline`):** Split parallel batch writes (`mapAsync(parallelism)`) from serialized progress updates (`mapAsync(1)`) on `background_jobs`.
- **Single-Query RBAC Lookup (`SlickUserRepository.getRolesAndPermissions`):** Replaced two sequential queries with a single `LEFT JOIN` query.
- **Strict Concurrency Cap (`JobPollerActor`):** Added `inFlightClaims` tracking (`activeJobs.size + inFlightClaims < maxConcurrentJobs`).
- **Upload Ownership & Readiness Enforcement (`JobController.submit`):** Added `UploadRepository.findByStorageKey` validation requiring `inputReference` to belong to the caller and have status `READY`.
- **Dependency Upgrades (Option A — Apache 2.0 Akka Baseline):** Updated PostgreSQL JDBC (`42.7.5`), Lettuce (`6.5.2.RELEASE`), Nimbus JOSE+JWT (`9.47`), Testcontainers (`1.20.4`), AWS SDK v2 S3 (`2.61.1`), and `sbt-scalafmt` (`2.5.4`).
- **Local Compile Fixes:** Fixed `PlatformSlickTables.profile` visibility (`protected`), added `import context.dispatcher` in `TaskWorkerActor`, and switched `JobStreamPipeline` JSON serialization to Play `Json.obj`.

## [1.1.0] - 2026-12-19

### Added
- **Upload Subsystem (M15):** Unified `ObjectStorageService` port supporting Local Disk (HMAC-SHA256 streaming) and AWS S3 / MinIO (`software.amazon.awssdk:s3` 2.61.1) across Direct Streaming (`<= 100 MiB`), Presigned Single-Part (`<= 5 GiB`), and Presigned Multipart (`100 MiB – 5 TiB`).
- **Slick Lifted Embedding (`PlatformSlickTables`):** Added type-safe `Table[T]` / `TableQuery[T]` definitions and custom `MappedColumnType` ADT mappers alongside Plain SQL for PostgreSQL-native clauses.
- **Database Evolution `3.sql`:** Added `file_uploads` and `file_upload_parts` tables.
- **Local S3 Testing:** Added MinIO service to `docker-compose.yml`.

## [1.0.0] - 2026-12-18

### Added
- Initial production-grade Scala 2.13 / Play 2.9.6 modular monolith scaffolding (M01–M13): PostgreSQL/Slick, JWT/OIDC, RBAC, Redis Lua token-bucket rate limiting, Akka Actors/Streams durable jobs, resilience policies, Prometheus/Grafana observability, GitHub Actions CI/CD, Dockerfile, Docker Compose, and Kubernetes manifests.
