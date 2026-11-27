CREATE TABLE sdui_custom_page (
    user_id varchar(255) NOT NULL,
    module_sha256 varchar(64) NOT NULL,
    section_type varchar(128) NOT NULL,
    ui_schema_hash varchar(64) NOT NULL,
    name varchar(200) NOT NULL,
    description varchar(2000) NOT NULL DEFAULT '',
    field_labels jsonb NOT NULL DEFAULT '{}'::jsonb,
    descriptor jsonb NOT NULL,
    updated_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, module_sha256, section_type)
);
CREATE INDEX idx_custom_page_schema ON sdui_custom_page (user_id, ui_schema_hash, section_type);

-- This stores identity for offline editing, never runtime readiness.
CREATE TABLE sdui_device_page_module (
    user_id varchar(255) NOT NULL,
    device_id varchar(255) NOT NULL,
    ui_schema_hash varchar(64) NOT NULL,
    boot_sha256 varchar(64) NOT NULL,
    PRIMARY KEY (user_id, device_id)
);
