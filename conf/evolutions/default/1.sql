# --- !Ups

CREATE EXTENSION IF NOT EXISTS "pgcrypto";

CREATE TABLE users (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    email           VARCHAR(255) NOT NULL UNIQUE,
    password_hash   VARCHAR(255),
    oidc_issuer     VARCHAR(512),
    oidc_subject    VARCHAR(255),
    email_verified  BOOLEAN NOT NULL DEFAULT FALSE,
    is_active       BOOLEAN NOT NULL DEFAULT TRUE,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_users_oidc_identity UNIQUE (oidc_issuer, oidc_subject)
);

CREATE TABLE roles (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name        VARCHAR(64) NOT NULL UNIQUE,
    description TEXT NOT NULL DEFAULT ''
);

CREATE TABLE permissions (
    id          UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name        VARCHAR(128) NOT NULL UNIQUE,
    description TEXT NOT NULL DEFAULT ''
);

CREATE TABLE user_roles (
    user_id     UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    role_id     UUID NOT NULL REFERENCES roles(id) ON DELETE CASCADE,
    assigned_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (user_id, role_id)
);

CREATE TABLE role_permissions (
    role_id       UUID NOT NULL REFERENCES roles(id) ON DELETE CASCADE,
    permission_id UUID NOT NULL REFERENCES permissions(id) ON DELETE CASCADE,
    PRIMARY KEY (role_id, permission_id)
);

CREATE TABLE refresh_tokens (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    family_id    UUID NOT NULL,
    token_hash   VARCHAR(128) NOT NULL UNIQUE,
    expires_at   TIMESTAMPTZ NOT NULL,
    revoked_at   TIMESTAMPTZ,
    replaced_by  UUID REFERENCES refresh_tokens(id),
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_refresh_tokens_family ON refresh_tokens(family_id);
CREATE INDEX idx_refresh_tokens_user_active ON refresh_tokens(user_id) WHERE revoked_at IS NULL;

CREATE TABLE oidc_login_transactions (
    state         VARCHAR(128) PRIMARY KEY,
    nonce         VARCHAR(128) NOT NULL,
    code_verifier VARCHAR(256) NOT NULL,
    redirect_to   VARCHAR(512) NOT NULL DEFAULT '/',
    expires_at    TIMESTAMPTZ NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE browser_sessions (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id      UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    session_hash VARCHAR(128) NOT NULL UNIQUE,
    expires_at   TIMESTAMPTZ NOT NULL,
    revoked_at   TIMESTAMPTZ,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_browser_sessions_user ON browser_sessions(user_id) WHERE revoked_at IS NULL;

CREATE TABLE audit_logs (
    id           UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    actor_id     UUID REFERENCES users(id),
    action       VARCHAR(128) NOT NULL,
    target_type  VARCHAR(64) NOT NULL,
    target_id    VARCHAR(128) NOT NULL,
    metadata     JSONB NOT NULL DEFAULT '{}'::jsonb,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- Seed baseline roles & permissions (no default admin password shipped)
INSERT INTO roles (name, description) VALUES
  ('user', 'Standard authenticated user'),
  ('operator', 'Background job operator'),
  ('auditor', 'Read-only security and job auditor'),
  ('admin', 'Platform administrator');

INSERT INTO permissions (name, description) VALUES
  ('jobs:submit', 'Submit background jobs'),
  ('jobs:read:own', 'Read own background jobs'),
  ('jobs:cancel:own', 'Cancel own background jobs'),
  ('jobs:read:any', 'Read any user background job'),
  ('jobs:manage:any', 'Cancel or retry any background job'),
  ('rbac:manage', 'Assign and revoke user roles');

INSERT INTO role_permissions (role_id, permission_id)
SELECT r.id, p.id FROM roles r, permissions p
WHERE (r.name = 'user'     AND p.name IN ('jobs:submit', 'jobs:read:own', 'jobs:cancel:own'))
   OR (r.name = 'operator' AND p.name IN ('jobs:submit', 'jobs:read:own', 'jobs:cancel:own', 'jobs:read:any', 'jobs:manage:any'))
   OR (r.name = 'auditor'  AND p.name IN ('jobs:read:any'))
   OR (r.name = 'admin');

# --- !Downs

DROP TABLE IF EXISTS audit_logs;
DROP TABLE IF EXISTS browser_sessions;
DROP TABLE IF EXISTS oidc_login_transactions;
DROP TABLE IF EXISTS refresh_tokens;
DROP TABLE IF EXISTS role_permissions;
DROP TABLE IF EXISTS user_roles;
DROP TABLE IF EXISTS permissions;
DROP TABLE IF EXISTS roles;
DROP TABLE IF EXISTS users;
