#!/usr/bin/env bash
set -euo pipefail

# Initializes Git and creates clean, conventional commits per milestone (M01-M14).
# Run from the repository root after unzipping.

if [ -d .git ]; then
  echo "Git repository already initialized. Aborting to avoid rewriting history."
  exit 1
fi

git init -b main

git add project/ build.sbt .scalafmt.conf .gitignore .env.example conf/application.conf conf/logback.xml conf/routes conf/health.routes app/api/ app/controllers/HealthController.scala app/errors/ app/infrastructure/execution/
git commit -m "chore(m01): scaffold Play 2.9.6 Scala 2.13 modular monolith with health probes and RFC 9457 errors"

git add conf/evolutions/default/1.sql conf/evolutions/default/2.sql app/domain/users/ app/repositories/contracts/JobRepository.scala app/repositories/slick/tables/ app/repositories/slick/SlickJobRepository.scala app/modules/PlatformModule.scala
git commit -m "feat(m02): add PostgreSQL Slick persistence, HikariCP config, and Play Evolutions"

git add conf/auth.routes app/security/passwords/ app/security/jwt/ app/actions/ app/controllers/AuthController.scala
git commit -m "feat(m03): implement JWT access token validation, BCrypt hashing, and API auth endpoints"

git add conf/oidc.routes app/security/oidc/ app/controllers/OidcAuthController.scala infrastructure/keycloak/
git commit -m "feat(m04): add Keycloak OIDC Authorization Code + PKCE S256 browser authentication"

git add conf/admin.routes app/controllers/AdminRbacController.scala app/domain/security/ app/filters/PlatformFilters.scala
git commit -m "feat(m05): add database-backed RBAC endpoints, CORS, and security headers filter"

git add app/infrastructure/redis/RedisRateLimiter.scala
git commit -m "feat(m06): implement distributed Redis atomic Lua token-bucket rate limiter"

git add app/actors/workers/ app/actors/supervisors/
git commit -m "feat(m07): add supervised Akka worker pool with OneForOneStrategy and DeathWatch"

git add conf/jobs.routes app/domain/jobs/ app/actors/jobs/ app/streams/ app/controllers/JobController.scala
git commit -m "feat(m08): implement durable background jobs with FOR UPDATE SKIP LOCKED and Akka Streams"

git add app/infrastructure/resilience/
git commit -m "feat(m09): add Akka CircuitBreaker and bounded exponential backoff retry policies"

git add test/ scripts/load-test.js
git commit -m "test(m10): add unit, Akka TestKit, Akka Streams, presigned upload, and k6 load tests"

git add app/observability/ app/controllers/MetricsController.scala infrastructure/prometheus/ infrastructure/grafana/
git commit -m "feat(m11): add Prometheus metrics, JSON structured logging, and Grafana/Prometheus provisioning"

git add .github/
git commit -m "ci(m12): add GitHub Actions CI, Trivy security scanning, and release workflows"

git add Dockerfile docker-compose.yml infrastructure/kubernetes/
git commit -m "build(m13): add multi-stage Dockerfile, Docker Compose stack, and Kubernetes deployment manifest"

git add app/repositories/contracts/UserRepository.scala app/repositories/slick/SlickUserRepository.scala app/actors/jobs/JobWorkerLifecycle.scala
git commit -m "fix(m14): wire DB-backed auth/RBAC repositories, JobWorkerLifecycle, and S3-capable JobPollerActor"

git add conf/evolutions/default/3.sql conf/uploads.routes app/domain/uploads/ app/repositories/contracts/UploadRepository.scala app/repositories/slick/SlickUploadRepository.scala app/infrastructure/storage/ app/controllers/UploadController.scala
git commit -m "feat(m15): implement AWS S3 & Local presigned single-part, direct streaming, and multipart upload APIs"

git add docs/ README.md AGENTS.md CHANGELOG.md SECURITY.md CONTRIBUTING.md scripts/init-milestone-commits.sh
git commit -m "docs: add principal code review, system design architecture guide, ADRs, and OpenAPI spec"

git log --oneline --decorate
