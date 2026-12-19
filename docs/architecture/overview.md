# Architecture Overview

`scala-backend-platform` is a **production-grade Scala 2.13 / Play Framework 2.9.6 modular monolith**.

## Layered Boundaries
- **HTTP Transport (`conf/*.routes`, `app/filters/`, `app/actions/`, `app/controllers/`):** Thin controllers, modular sub-routers, correlation IDs, CORS, security headers, RFC 9457 error formatting.
- **Domain (`app/domain/`):** Immutable case classes and sealed ADTs (`JobStatus`, `UploadMode`, `UploadStatus`) with zero Play or Slick imports.
- **Persistence (`app/repositories/contracts/`, `app/repositories/slick/`):** Typed repository traits implemented via Slick + PostgreSQL 16 (`HikariCP`).
- **Storage Port (`app/infrastructure/storage/`):** `ObjectStorageService` with pluggable `LocalPresignedStorageService` and `S3PresignedStorageService` (AWS SDK v2 `2.61.1`).
- **Concurrency (`app/actors/`, `app/streams/`):** Supervised Akka worker pool, `JobPollerActor`, and backpressured `JobStreamPipeline`.

See full system diagrams in `docs/diagrams/01-system-and-component-architecture.md` and trade-off matrices in `docs/architecture/SYSTEM_DESIGN_AND_TECH_STACK.md`.
