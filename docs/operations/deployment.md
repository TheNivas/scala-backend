# Deployment Guide

## Container Build
```bash
docker build -t scala-backend-platform:1.1.0 .
```
The multi-stage `Dockerfile` runs as non-root user `platform` with `-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0`.

## Production Checklist
- Set `PLAY_HTTP_SECRET_KEY`, `JWT_SIGNING_SECRET`, and `STORAGE_PRESIGN_SECRET` from a secrets manager (minimum 32 random bytes each).
- Keep `DB_EVOLUTIONS_AUTO_APPLY=false` on application pods; run migrations via a dedicated pre-rollout job.
- Set `STORAGE_PROVIDER=s3` with IAM Role for Service Accounts (IRSA) instead of static AWS keys.
- Restrict `/metrics`, PostgreSQL, and Redis to internal cluster networks.
- Configure an S3 Lifecycle rule to abort incomplete multipart uploads after 24 hours.
