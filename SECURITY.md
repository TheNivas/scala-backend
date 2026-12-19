# Security Policy

## Reporting a Vulnerability
Do not open public GitHub issues for security vulnerabilities. Report suspected vulnerabilities privately to the repository maintainers with reproduction steps and impact assessment.

## Security Controls Implemented
- **Password Hashing:** BCrypt (work factor 12) executed on dedicated `blocking-io-dispatcher`.
- **JWT Access Tokens:** Explicit `HS256` algorithm allow-list (Nimbus JOSE + JWT), strict `iss`, `aud`, `exp`, `nbf`, `sub`, and `token_type` validation.
- **Refresh Tokens:** 256-bit cryptographically random opaque tokens stored as SHA-256 hashes; transactional single-use rotation (`SELECT ... FOR UPDATE`) with reuse detection that commits full token-family revocation.
- **OIDC Browser Auth:** Authorization Code + PKCE (`S256`), state/nonce validation, server-side sessions, `HttpOnly`/`Secure`/`SameSite` cookies.
- **Authorization:** Database-backed permission checks (`RBAC`) + resource ownership validation (deny-by-default) + immutable `audit_logs`.
- **Rate Limiting:** Redis atomic Lua token bucket; **fail-closed** on authentication, upload presigning, and job submission endpoints.
- **File Uploads:** UUID-generated storage keys (blocks path traversal), constant-time HMAC verification (`MessageDigest.isEqual`), strict MIME allow-list, hard byte caps, and streaming SHA-256 verification.
- **HTTP Hardening:** `AllowedHostsFilter`, `CORSFilter`, `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, HSTS, and RFC 9457 Problem Details without internal stack-trace disclosure.
- **Akka 2.6.20 Risk Disclosure:** Akka 2.6.20 is the final Apache 2.0 release and no longer receives upstream security patches. All Akka usage is isolated under `app/actors/` and `app/streams/` for practical migration to Apache Pekko (`org.apache.pekko`).
