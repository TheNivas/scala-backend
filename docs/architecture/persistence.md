# Persistence & Database Architecture

- **Engine:** PostgreSQL 16 with `HikariCP` (`maxConnections = 20`, `numThreads = 16`).
- **Migrations:** Play Evolutions (`conf/evolutions/default/1.sql`, `2.sql`, `3.sql`) with `autoApply = false` in production so replicas never race on DDL.

## Hybrid Slick Strategy: Lifted Embedding + Plain SQL + JDBC Batching

| Pattern | Where Used | Why |
|---|---|---|
| **Slick Lifted Embedding** (`PlatformSlickTables` — `Table[T]`, `TableQuery[T]`, `MappedColumnType`) | `SlickUserRepository` (`createUser`, `findByEmail`, `findById`, `storeRefreshToken`, `revokeAllRefreshTokensForUser`, `listRoles`), `SlickUploadRepository` (`create`, `findById`, `findByStorageKey`, `markFailed`, `markAborted`, `listParts`), `SlickJobRepository` (`insertJobErrors` `++=`, `listErrors`) | Compile-time type safety, automatic ADT-to-`VARCHAR` mapping (`JobStatus`, `UploadMode`, `UploadStatus`), and composable pagination. |
| **JDBC Batch Upsert (`SimpleDBIO`)** | `SlickJobRepository.insertImportedBatch` (`PreparedStatement.addBatch()` + `executeBatch()` with `ON CONFLICT DO NOTHING`) | Executes a 500-row batch in a single JDBC batch round-trip instead of 500 individual SQL statements. |
| **Slick Plain SQL** (`sql"""..."""` / `sqlu"""..."""`) | `SlickJobRepository` (`claimNextJob` with `FOR UPDATE SKIP LOCKED`, atomic progress deltas), `SlickUserRepository` (`getRolesAndPermissions` single `LEFT JOIN`, `rotateRefreshToken` with `SELECT ... FOR UPDATE`, `assignRole` with `jsonb_build_object`), `SlickUploadRepository` (`upsertPart` with `ON CONFLICT DO UPDATE`) | Expresses PostgreSQL-native locking, conflict handling, single-hop outer joins, and JSONB cleanly inside Slick's async `DBIO` transaction model. |

## Key Indexes
- `idx_jobs_claimable` partial index on `(next_retry_at NULLS FIRST, created_at) WHERE status = 'QUEUED'` for fast `FOR UPDATE SKIP LOCKED` claiming.
- `idx_jobs_expired_lease` partial index on `(lease_expires_at) WHERE status = 'RUNNING'` for lease reaping.
- `uq_imported_records_job_key` unique constraint on `(job_id, external_key)` powering `ON CONFLICT DO NOTHING` idempotency.
- `uq_jobs_owner_idempotency` unique constraint on `(owner_id, idempotency_key)` preventing duplicate job submissions.

See ERD in `docs/diagrams/05-database-erd-cicd-and-deployment.md`.
