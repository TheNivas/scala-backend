# ADR 0007: Server-Side Browser Sessions
- **Status:** Accepted
- **Decision:** Store hashed session IDs in PostgreSQL `browser_sessions` with `HttpOnly`/`Secure`/`SameSite=Lax` cookies instead of storing tokens in browser `localStorage`.
