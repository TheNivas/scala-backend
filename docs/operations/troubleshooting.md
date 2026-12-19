# Operational Troubleshooting Runbook

| Symptom | First Checks | Mitigation |
|---|---|---|
| `/ready` returns `503` | Inspect JSON body (`database` vs `redis` status) | Verify PG HikariCP pool exhaustion or Redis connectivity. |
| Spike in `429` on `/api/v1/auth/login` | Check `platform_redis_errors_total` in Prometheus | Auth rate limiter is fail-closed; restore Redis connectivity. |
| Jobs stuck in `RUNNING` | Query `background_jobs WHERE status='RUNNING' AND lease_expires_at < NOW()` | Verify `JobPollerActor` lease reaper is running; check worker logs by `jobId`. |
| S3 Multipart `CompleteMultipartUpload` fails | Verify all parts except last are `>= 5 MiB` and ETags match exact S3 quotes | Retry failed parts or call `POST /api/v1/uploads/multipart/:id/abort`. |
| High HTTP p99 latency | Check `platform_http_request_duration_seconds` and JVM GC metrics | Verify blocking work isn't leaking onto Akka default dispatcher. |
