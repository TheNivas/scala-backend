# Distributed Rate Limiting Architecture

- **Store:** Redis 7 accessed via non-blocking Lettuce (`6.3.2.RELEASE`).
- **Algorithm:** Token bucket executed atomically inside a single Redis Lua script (`EVAL`) using Redis server `TIME` to eliminate application-node clock skew.
- **Degradation Policies:**
  - `auth_login`, `upload_presign`, `job_submit`: **fail-closed** (`failClosed = true`) during Redis outages to protect credentials and compute capacity.
  - `apiDefault`: **fail-open** (`failClosed = false`) to preserve read availability.
- **Headers:** Returns `429 Too Many Requests` (RFC 9457) with `Retry-After`.

See flowchart in `docs/diagrams/04-rate-limiting-actors-streams-and-jobs.md`.
