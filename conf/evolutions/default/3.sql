# --- !Ups

CREATE TABLE file_uploads (
    id                  UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    owner_id            UUID NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    storage_provider    VARCHAR(32) NOT NULL CHECK (storage_provider IN ('local', 's3')),
    upload_mode         VARCHAR(32) NOT NULL CHECK (upload_mode IN ('PRESIGNED_SINGLE', 'DIRECT', 'MULTIPART')),
    storage_key         VARCHAR(1024) NOT NULL UNIQUE,
    external_upload_id  VARCHAR(512),
    original_filename   VARCHAR(255) NOT NULL,
    content_type        VARCHAR(128) NOT NULL,
    expected_size_bytes BIGINT NOT NULL CHECK (expected_size_bytes > 0),
    actual_size_bytes   BIGINT CHECK (actual_size_bytes IS NULL OR actual_size_bytes >= 0),
    sha256_checksum     VARCHAR(64),
    etag                VARCHAR(128),
    status              VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'IN_PROGRESS', 'UPLOADED', 'READY', 'FAILED', 'ABORTED', 'EXPIRED')),
    expires_at          TIMESTAMPTZ NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_file_uploads_owner_created ON file_uploads(owner_id, created_at DESC);
CREATE INDEX idx_file_uploads_pending_expiry ON file_uploads(expires_at) WHERE status IN ('PENDING', 'IN_PROGRESS');

CREATE TABLE file_upload_parts (
    upload_id           UUID NOT NULL REFERENCES file_uploads(id) ON DELETE CASCADE,
    part_number         INT NOT NULL CHECK (part_number >= 1 AND part_number <= 10000),
    etag                VARCHAR(128) NOT NULL,
    size_bytes          BIGINT NOT NULL CHECK (size_bytes > 0),
    sha256_checksum     VARCHAR(64),
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (upload_id, part_number)
);

# --- !Downs

DROP TABLE IF EXISTS file_upload_parts;
DROP TABLE IF EXISTS file_uploads;
