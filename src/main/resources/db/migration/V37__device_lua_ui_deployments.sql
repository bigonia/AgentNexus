CREATE TABLE sdui_lua_deployment (
    id varchar(36) PRIMARY KEY,
    user_id varchar(255) NOT NULL REFERENCES platform_user(id) ON DELETE CASCADE,
    device_id varchar(64) NOT NULL REFERENCES sdui_device(device_id) ON DELETE CASCADE,
    request_id varchar(80) NOT NULL,
    resource_id varchar(36),
    target_sha256 varchar(64),
    title varchar(200) NOT NULL,
    state varchar(32) NOT NULL,
    previous_mode varchar(16),
    previous_sha256 varchar(64),
    transfer_job_id varchar(36),
    observation jsonb,
    error text,
    deadline timestamptz,
    next_check_at timestamptz NOT NULL DEFAULT now(),
    lease_id varchar(36),
    lease_until timestamptz,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(user_id, device_id, request_id),
    CHECK (state IN ('preparing','importing','selecting','awaiting_restart','restart_requested',
        'verifying','active','failed','runtime_failed','drifted','superseded')),
    CHECK (target_sha256 IS NULL OR target_sha256 ~ '^[0-9a-f]{64}$')
);
CREATE UNIQUE INDEX uq_lua_deployment_pending ON sdui_lua_deployment(device_id)
    WHERE state IN ('preparing','importing','selecting','awaiting_restart','restart_requested','verifying');
CREATE INDEX idx_lua_deployment_history ON sdui_lua_deployment(user_id,device_id,created_at DESC);
CREATE INDEX idx_lua_deployment_due ON sdui_lua_deployment(next_check_at)
    WHERE state IN ('preparing','importing','selecting','awaiting_restart','restart_requested','verifying','active');
