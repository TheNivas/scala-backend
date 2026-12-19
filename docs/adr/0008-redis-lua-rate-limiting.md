# ADR 0008: Redis Atomic Lua Token-Bucket Rate Limiting
- **Status:** Accepted
- **Decision:** Execute token-bucket math in a single atomic Redis Lua script using Redis `TIME`, with fail-closed enforcement for auth/upload/job endpoints.
