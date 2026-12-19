# ADR 0003: At-Least-Once Durable Job Execution with Idempotency

- **Status:** Accepted
- **Context:** Distributed workers can crash mid-stream or lose leases.
- **Decision:** Use PostgreSQL `FOR UPDATE SKIP LOCKED` with lease expiration, fencing version checks, and `ON CONFLICT (job_id, external_key) DO NOTHING` idempotent writes.
- **Consequences:** Guarantees at-least-once execution without duplicate side effects in PostgreSQL.
