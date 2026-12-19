# --- !Ups

CREATE TABLE background_jobs (
    id                    UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_id              UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    job_type              VARCHAR(64) NOT NULL,
    status                VARCHAR(32) NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')),
    input_reference       VARCHAR(1024) NOT NULL,
    idempotency_key       VARCHAR(128),
    total_records         BIGINT CHECK (total_records IS NULL OR total_records >= 0),
    processed_records     BIGINT NOT NULL DEFAULT 0 CHECK (processed_records >= 0),
    successful_records    BIGINT NOT NULL DEFAULT 0 CHECK (successful_records >= 0),
    failed_records        BIGINT NOT NULL DEFAULT 0 CHECK (failed_records >= 0),
    attempt_count         INT NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    max_attempts          INT NOT NULL DEFAULT 3 CHECK (max_attempts >= 1),
    error_summary         TEXT,
    worker_id             VARCHAR(128),
    lease_expires_at      TIMESTAMPTZ,
    next_retry_at         TIMESTAMPTZ,
    version               BIGINT NOT NULL DEFAULT 1,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    started_at            TIMESTAMPTZ,
    completed_at          TIMESTAMPTZ,
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_jobs_owner_idempotency UNIQUE (owner_id, idempotency_key)
);

-- Index for atomic FOR UPDATE SKIP LOCKED claiming
CREATE INDEX idx_jobs_claimable ON background_jobs(next_retry_at NULLS FIRST, created_at)
  WHERE status = 'QUEUED';

-- Index for expired lease recovery
CREATE INDEX idx_jobs_expired_lease ON background_jobs(lease_expires_at)
  WHERE status = 'RUNNING';

CREATE INDEX idx_jobs_owner_created ON background_jobs(owner_id, created_at DESC);
CREATE INDEX idx_jobs_status ON background_jobs(status);

CREATE TABLE job_attempts (
    id             UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    job_id         UUID NOT NULL REFERENCES background_jobs(id) ON DELETE CASCADE,
    attempt_number INT NOT NULL CHECK (attempt_number >= 1),
    worker_id      VARCHAR(128) NOT NULL,
    status         VARCHAR(32) NOT NULL,
    error_message  TEXT,
    started_at     TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    finished_at    TIMESTAMPTZ
);

CREATE INDEX idx_job_attempts_job_id ON job_attempts(job_id, attempt_number DESC);

CREATE TABLE job_errors (
    id            UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    job_id        UUID NOT NULL REFERENCES background_jobs(id) ON DELETE CASCADE,
    record_index  BIGINT NOT NULL,
    error_code    VARCHAR(64) NOT NULL,
    error_message TEXT NOT NULL,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_job_errors_job_id ON job_errors(job_id, record_index ASC);

-- Target table for idempotent dataset ingestion (M08)
CREATE TABLE imported_records (
    id              UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    job_id          UUID NOT NULL REFERENCES background_jobs(id) ON DELETE CASCADE,
    external_key    VARCHAR(255) NOT NULL,
    payload         JSONB NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_imported_records_job_key UNIQUE (job_id, external_key)
);

# --- !Downs

DROP TABLE IF EXISTS imported_records;
DROP TABLE IF EXISTS job_errors;
DROP TABLE IF EXISTS job_attempts;
DROP TABLE IF EXISTS background_jobs;
