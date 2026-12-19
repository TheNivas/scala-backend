# ADR 0006: Dual Authentication Model (JWT API + OIDC Browser)
- **Status:** Accepted
- **Decision:** Use short-lived JWT + opaque rotating refresh tokens for API clients, and Keycloak OIDC (PKCE S256) + server-side sessions for browser clients.
