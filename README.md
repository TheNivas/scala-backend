# Scala Backend Platform (`v1.4.0`)

Production-grade **Scala 2.13.16 / Play Framework 2.9.6** modular monolith demonstrating enterprise backend engineering: DB-backed JWT & Keycloak OIDC auth, typed `Privilege` RBAC + Play `ActionFilter` authorization, Redis Lua distributed rate limiting, AWS S3 & Local Direct/Presigned/Multipart large-file uploads, `JobSupervisionActor` -> `JobEntityActor` entity layer, backpressured Akka Streams durable jobs (JDBC batch upserts), W3C `traceId`/`spanId` MDC propagation, Prometheus/Grafana observability, and CI/CD.

## Technology Stack

| Component | Version |
|---|---|
| Scala / JDK / sbt | Scala 2.13.16, Java 25 LTS, sbt 1.10.7 |
| Web & Concurrency | Play Framework 2.9.6, Akka 2.6.21 (Actors & Streams, Apache 2.0) |
| Database | PostgreSQL 16 (JDBC `42.7.5`), Play Slick 5.4.0 (Lifted + Plain SQL + JDBC Batch), HikariCP 5.1.0 |
| Object Storage | AWS SDK for Java v2 S3 (`2.61.1`), Local HMAC Streaming, MinIO |
| Cache & Rate Limit | Redis 7, Lettuce `6.5.2.RELEASE` (Atomic Lua Token Bucket) |
| Auth & Security | Nimbus JOSE + JWT `9.47`, BCrypt `0.4`, Keycloak 26.1 (OIDC + PKCE S256), `Privilege` ADT |
| Observability | Prometheus 0.16.0, Grafana 11.3, Logstash JSON (`requestId`, `traceId`, `spanId`) |

## Architecture & Flow Diagrams

All Mermaid architecture and sequence diagrams live in `docs/diagrams/`:

- `docs/diagrams/01-system-and-component-architecture.md` — System topology & component boundaries
- `docs/diagrams/02-authentication-and-rbac-flows.md` — API Login, Transactional Refresh Rotation & Reuse Detection, Keycloak OIDC PKCE, RBAC/BOLA flow
- `docs/diagrams/03-upload-flows-direct-presigned-multipart.md` — Direct Upload, Presigned Single-Part S3, Presigned Multipart S3 (parallel + abort)
- `docs/diagrams/04-rate-limiting-actors-streams-and-jobs.md` — Redis Lua Token Bucket, `JobSupervisionActor` -> `JobEntityActor` & Worker Pool Supervision, Job Lifecycle, Lock-Free Akka Streams Pipeline, Circuit Breaker
- `docs/diagrams/05-database-erd-cicd-and-deployment.md` — PostgreSQL ERD, GitHub Actions CI/CD, Kubernetes Topology

## Documentation Index

- **System Design & Trade-Offs:** `docs/architecture/SYSTEM_DESIGN_AND_TECH_STACK.md`
- **Architecture Modules:** `docs/architecture/{overview,authentication,authorization,persistence,rate-limiting,actors,streams,uploads,resilience,observability}.md`
- **Operations Runbooks:** `docs/operations/{local-development,deployment,database-migrations,backup-and-restore,troubleshooting}.md`
- **ADRs:** `docs/adr/0001` – `0010`
- **API Spec & Modular Play-Swagger Routes:** `docs/api/openapi.yaml` & `conf/{routes,health,auth,oidc,admin,jobs,uploads}.routes`
- **Code Review & Validation:** `docs/repository-audit.md`, `docs/CODE_REVIEW.md`, `docs/validation-report.md`, `docs/milestones.md`

## Quick Start

```bash
cp .env.example .env
bash scripts/init-milestone-commits.sh
docker compose up -d postgres redis minio keycloak prometheus grafana
sbt clean compile Test/compile test
sbt run
```
