CREATE TABLE sdui_lua_preview_record (
    id varchar(36) PRIMARY KEY,
    user_id varchar(255) NOT NULL,
    kind varchar(16) NOT NULL,
    payload jsonb NOT NULL,
    expires_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP + INTERVAL '24 hours'
);
CREATE INDEX idx_lua_preview_expiry ON sdui_lua_preview_record (expires_at);
CREATE INDEX idx_lua_preview_owner ON sdui_lua_preview_record (user_id, kind);
CREATE TABLE sdui_lua_preview_image (
    preview_id varchar(36) NOT NULL REFERENCES sdui_lua_preview_record(id) ON DELETE CASCADE,
    image_index integer NOT NULL,
    png bytea NOT NULL,
    PRIMARY KEY (preview_id, image_index)
);
CREATE TABLE sdui_lua_preview_provenance (
    user_id varchar(255) NOT NULL,
    resource_id varchar(255) NOT NULL,
    device_id varchar(255) NOT NULL,
    payload jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, resource_id, device_id)
);

ALTER TABLE sdui_lua_deployment ADD COLUMN verification jsonb;
