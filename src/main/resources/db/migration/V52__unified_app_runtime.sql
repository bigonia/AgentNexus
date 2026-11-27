-- Unified runtime: instance state on the installation plus run records.
ALTER TABLE sdui_app_installation ADD COLUMN state jsonb NOT NULL DEFAULT '{}'::jsonb;

CREATE TABLE sdui_app_run (
    id varchar(128) PRIMARY KEY,
    user_id varchar(255) NOT NULL REFERENCES platform_user(id),
    installation_id varchar(128) NOT NULL REFERENCES sdui_app_installation(id),
    operation varchar(64) NOT NULL,
    input jsonb NOT NULL,
    status varchar(32) NOT NULL,
    result jsonb,
    error text,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_sdui_app_run_installation ON sdui_app_run(installation_id, created_at DESC);
