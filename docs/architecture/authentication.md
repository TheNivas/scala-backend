# Authentication Architecture

The platform separates **machine-to-machine / API authentication** from **browser OIDC authentication**:

1. **API Clients (`/api/v1/auth/*`):**
   - BCrypt (cost 12) password hashing executed on `BlockingExecutionContext`.
   - Short-lived JWT access tokens (15m) signed with explicit `HS256` algorithm enforcement via Nimbus JOSE + JWT.
   - Opaque 256-bit refresh tokens stored as SHA-256 hashes in `refresh_tokens`.
   - Transactional single-use rotation (`SELECT ... FOR UPDATE`) with reuse detection that **commits** full token-family revocation before returning `401 Unauthorized`.

2. **Browser Clients (`/auth/oidc/*`):**
   - Keycloak 26.1 Authorization Code flow with **PKCE (`S256`)**, `state`, and `nonce` persisted in `oidc_login_transactions`.
   - Identity mapped via stable `(oidc_issuer, oidc_subject)` tuple.
   - Server-side sessions stored in `browser_sessions` with `HttpOnly`, `Secure`, `SameSite=Lax` cookie (`PLATFORM_SID`).

See sequence diagrams in `docs/diagrams/02-authentication-and-rbac-flows.md`.

## Multi-Session Management (Redis)
- `RedisSessionService` stores `session:{sessionId}` hashes, `user:sessions:{userId}` ZSETs, and `jwt:revoked:{jti}` keys with atomic Lua max-device eviction (`platform.sessions.maxPerUser = 5`).
- Endpoints: `GET /api/v1/auth/sessions`, `DELETE /api/v1/auth/sessions/:sessionId`, single-device `POST /api/v1/auth/logout`, and `POST /api/v1/auth/logout-all`.
