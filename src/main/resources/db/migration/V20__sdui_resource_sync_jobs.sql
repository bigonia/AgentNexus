CREATE TABLE sdui_resource_sync_job (
    user_id varchar(255) NOT NULL,
    id varchar(36) PRIMARY KEY,
    device_id varchar(64) NOT NULL,
    kind varchar(16) NOT NULL CHECK (kind IN ('transfer', 'reconcile', 'consume', 'remove', 'abort')),
    params jsonb NOT NULL DEFAULT '{}'::jsonb,
    sha256 varchar(64),
    type varchar(32),
    size bigint CHECK (size IS NULL OR size >= 0),
    state varchar(16) NOT NULL CHECK (state IN ('queued', 'running', 'waiting', 'succeeded', 'failed', 'cancelled')),
    phase varchar(16),
    safe_offset bigint CHECK (safe_offset IS NULL OR safe_offset BETWEEN 0 AND 4294967295),
    transfer_id varchar(32),
    connection_generation bigint CHECK (connection_generation IS NULL OR connection_generation BETWEEN 0 AND 4294967295),
    attempt integer NOT NULL DEFAULT 0 CHECK (attempt >= 0),
    next_attempt_at timestamp,
    lease_until timestamp,
    last_error varchar(256),
    created_at timestamp NOT NULL DEFAULT now(),
    updated_at timestamp NOT NULL DEFAULT now(),
    row_version bigint NOT NULL DEFAULT 0
);

CREATE INDEX ix_sdui_resource_job_due
    ON sdui_resource_sync_job (state, next_attempt_at, created_at);
CREATE INDEX ix_sdui_resource_job_lease
    ON sdui_resource_sync_job (state, lease_until);
CREATE INDEX ix_sdui_resource_job_device
    ON sdui_resource_sync_job (user_id, device_id, created_at DESC);
CREATE UNIQUE INDEX uq_sdui_resource_job_active_transfer
    ON sdui_resource_sync_job (user_id, device_id, sha256)
    WHERE kind = 'transfer' AND state IN ('queued', 'running', 'waiting');
