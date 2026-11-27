-- Unified installation: freeze a definition revision with role bindings and per-device readiness.
-- Terminal rule compilation / sinking and runtime execution are separate later increments; this records
-- the frozen installation and capability-check result so app_install / app_status / app_control work end-to-end.
CREATE TABLE sdui_app_installation (
    id varchar(128) PRIMARY KEY,
    user_id varchar(255) NOT NULL REFERENCES platform_user(id),
    app_id varchar(128) NOT NULL,
    revision integer NOT NULL CHECK (revision > 0),
    request_id varchar(128),
    role_bindings jsonb NOT NULL CHECK (jsonb_typeof(role_bindings) = 'object'),
    enabled boolean NOT NULL DEFAULT true,
    status varchar(32) NOT NULL DEFAULT 'installed',
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (user_id, request_id)
);
CREATE INDEX idx_sdui_app_installation_owner ON sdui_app_installation(user_id, app_id);

CREATE TABLE sdui_app_install_device (
    installation_id varchar(128) NOT NULL REFERENCES sdui_app_installation(id),
    device_id varchar(128) NOT NULL,
    role varchar(64) NOT NULL,
    status varchar(32) NOT NULL,
    error text,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (installation_id, device_id)
);
