-- Follow-up changes after the already-applied V21 migration.
ALTER TABLE sdui_resource_sync_job
    ADD COLUMN resource_id varchar(36),
    ADD COLUMN cancel_requested boolean NOT NULL DEFAULT false,
    ADD COLUMN cleanup_pending boolean NOT NULL DEFAULT false;
UPDATE sdui_resource_sync_job
SET resource_id = params->>'resourceId',
    cancel_requested = COALESCE((params->>'cancelRequested')::boolean, false)
                       AND state IN ('queued', 'running', 'waiting'),
    cleanup_pending = kind = 'transfer' AND state IN ('running', 'waiting'),
    params = params - 'resourceId' - 'versionId' - 'cancelRequested';

ALTER TABLE sdui_device_storage DROP COLUMN resource_failures;

ALTER TABLE sdui_device_storage
    ADD COLUMN pending_transfer_known boolean NOT NULL DEFAULT false;

ALTER TABLE sdui_resource_sync_job DROP CONSTRAINT sdui_resource_sync_job_state_check;
UPDATE sdui_resource_sync_job SET state = 'paused' WHERE state = 'waiting';
ALTER TABLE sdui_resource_sync_job ADD CONSTRAINT ck_sdui_resource_job_state
    CHECK (state IN ('queued', 'running', 'paused', 'cancelling', 'succeeded', 'failed', 'cancelled'));
DROP INDEX IF EXISTS uq_sdui_resource_job_active_transfer;
CREATE UNIQUE INDEX uq_sdui_resource_job_active_transfer
    ON sdui_resource_sync_job (user_id, device_id, sha256)
    WHERE kind = 'transfer' AND state IN ('queued', 'running', 'paused', 'cancelling');

CREATE TABLE sdui_resource_file_cleanup (
    id              varchar(36) PRIMARY KEY,
    user_id         varchar(255) NOT NULL,
    storage_key     varchar(160) NOT NULL,
    attempts        integer NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at timestamp NOT NULL,
    last_error      varchar(256),
    created_at      timestamp NOT NULL DEFAULT now(),
    CONSTRAINT uq_sdui_resource_file_cleanup_user_key UNIQUE (user_id, storage_key)
);
CREATE INDEX ix_sdui_resource_file_cleanup_due
    ON sdui_resource_file_cleanup (user_id, next_attempt_at);
