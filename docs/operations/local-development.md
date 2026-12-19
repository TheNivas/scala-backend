# Local Development Guide

## Prerequisites
- Java 25 LTS (Temurin)
- sbt 1.10.7
- Docker & Docker Compose v2

## Startup
```bash
cp .env.example .env
docker compose up -d postgres redis minio keycloak prometheus grafana
sbt clean compile Test/compile test
sbt run
```

## Testing S3 Mode Locally with MinIO
1. Open MinIO Console at `http://localhost:9091` (`minioadmin` / `minioadmin`) and create bucket `scala-platform-uploads`.
2. Export `STORAGE_PROVIDER=s3`, `S3_ENDPOINT_OVERRIDE=http://localhost:9001`, `S3_FORCE_PATH_STYLE=true`, `AWS_ACCESS_KEY_ID=minioadmin`, `AWS_SECRET_ACCESS_KEY=minioadmin`.
3. Restart `sbt run` and call `POST /api/v1/uploads/presign` or `POST /api/v1/uploads/multipart/initiate`.
