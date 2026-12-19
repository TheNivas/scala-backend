# Authentication, Refresh Rotation, OIDC & RBAC Flows

## API Login & JWT Issuance
```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant Auth as AuthController
    participant RL as RedisRateLimiter
    participant Hash as PasswordHasher (BlockingEC)
    participant DB as PostgreSQL
    participant JWT as JwtService

    Client->>Auth: POST /api/v1/auth/login {email, password}
    Auth->>RL: check(clientIP, auth_login, failClosed=true)
    alt Rate Limit Exceeded
        RL-->>Auth: denied (Retry-After)
        Auth-->>Client: 429 Too Many Requests
    else Allowed
        Auth->>DB: findByEmail(email)
        Auth->>Hash: BCrypt.checkpw(password, passwordHash)
        Auth->>DB: getRolesAndPermissions(userId)
        Auth->>DB: storeRefreshToken(userId, familyId, sha256(opaqueToken), exp)
        Auth->>JWT: issueAccessToken(userId, email, roles, permissions, TTL=15m)
        Auth-->>Client: 200 OK {accessToken, refreshToken, expiresIn: 900}
    end
```

## Transactional Refresh Token Rotation & Reuse Detection
```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant Auth as AuthController
    participant DB as PostgreSQL (refresh_tokens)

    Client->>Auth: POST /api/v1/auth/refresh {refreshToken}
    Auth->>DB: BEGIN TX -> SELECT ... WHERE token_hash = sha256(tok) FOR UPDATE
    alt Token Active & Unexpired
        DB->>DB: INSERT new refresh_token (same family_id)
        DB->>DB: UPDATE old token SET revoked_at=NOW(), replaced_by=new_id
        DB-->>Auth: COMMIT -> Rotated(user, roles, perms)
        Auth-->>Client: 200 OK {newAccessToken, newRefreshToken}
    else Token Already Revoked / Replaced (THEFT / REUSE!)
        DB->>DB: UPDATE refresh_tokens SET revoked_at=NOW() WHERE family_id = tok.family_id
        DB-->>Auth: COMMIT (Never Rollback!) -> TokenReuseDetected
        Auth-->>Client: 401 Unauthorized (Token family revoked)
    end
```

## Keycloak OIDC Browser Login (Authorization Code + PKCE S256)
```mermaid
sequenceDiagram
    autonumber
    actor Browser
    participant App as OidcAuthController
    participant KC as Keycloak 26.1
    participant DB as PostgreSQL

    Browser->>App: GET /auth/oidc/login
    App->>App: Generate state, nonce, code_verifier, code_challenge=S256(verifier)
    App->>DB: Store oidc_login_transactions (state, nonce, code_verifier, expires_at)
    App-->>Browser: 303 Redirect -> Keycloak /protocol/openid-connect/auth

    Browser->>KC: Authenticate user & consent
    KC-->>Browser: 302 Redirect -> /auth/oidc/callback?code=...&state=...
    Browser->>App: GET /auth/oidc/callback?code=...&state=...
    App->>DB: Validate & consume state transaction
    App->>KC: POST /token (code + code_verifier + client_secret)
    KC-->>App: ID Token + Access Token
    App->>App: Verify ID Token signature (JWKS), iss, aud, exp, nonce
    App->>DB: Map (oidc_issuer, oidc_subject) -> Create hashed browser_session
    App-->>Browser: 200 OK + Set-Cookie: PLATFORM_SID (HttpOnly, Secure, SameSite=Lax)
```

## RBAC Permission Resolution & Ownership Check
```mermaid
flowchart TD
    REQ[Incoming Request] --> AUTH{Valid Bearer JWT / Session?}
    AUTH -- No --> E401[401 Unauthorized]
    AUTH -- Yes --> PERM{Principal holds required permission?}
    PERM -- No --> E403[403 Forbidden]
    PERM -- Yes --> OWN{Resource-scoped endpoint?}
    OWN -- No --> ALLOW[Execute Controller Action]
    OWN -- Yes --> CHECK{ownerId == principal.userId OR holds *:any?}
    CHECK -- No --> E403B[403 Forbidden - BOLA Blocked]
    CHECK -- Yes --> ALLOW
```
