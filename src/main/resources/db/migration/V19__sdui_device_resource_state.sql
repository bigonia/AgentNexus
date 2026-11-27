CREATE TABLE sdui_device_resource_assignment (
    id                 varchar(36) PRIMARY KEY,
    user_id            varchar(255) NOT NULL,
    device_id          varchar(64) NOT NULL,
    resource_id        varchar(36) NOT NULL,
    version_id         varchar(36) NOT NULL,
    source_refs        jsonb NOT NULL DEFAULT '[]'::jsonb,
    desired_revision   bigint NOT NULL DEFAULT 1 CHECK (desired_revision >= 1),
    row_version        bigint NOT NULL DEFAULT 0,
    CONSTRAINT uq_sdui_resource_assignment UNIQUE (user_id, device_id, resource_id, version_id),
    CONSTRAINT fk_sdui_assignment_resource FOREIGN KEY (user_id, resource_id)
        REFERENCES sdui_resource (user_id, id),
    CONSTRAINT fk_sdui_assignment_version FOREIGN KEY (user_id, resource_id, version_id)
        REFERENCES sdui_resource_version (user_id, resource_id, id)
);
CREATE INDEX idx_sdui_resource_assignment_device
    ON sdui_device_resource_assignment (user_id, device_id);

CREATE TABLE sdui_device_storage (
    storage_id             varchar(36) PRIMARY KEY,
    user_id                varchar(255) NOT NULL,
    device_id              varchar(64) NOT NULL,
    state                  varchar(24) NOT NULL,
    supported              boolean NOT NULL DEFAULT false,
    limits                 jsonb NOT NULL DEFAULT '{}'::jsonb,
    capacity_bytes         bigint,
    free_bytes             bigint,
    inventory_generation   bigint CHECK (inventory_generation BETWEEN 0 AND 4294967295),
    inventory_items        jsonb NOT NULL DEFAULT '[]'::jsonb,
    pending_transfer       jsonb,
    connection_generation  bigint NOT NULL DEFAULT 0,
    observation_revision   bigint NOT NULL DEFAULT 0,
    verified_at            timestamp(6) without time zone,
    valid                  boolean NOT NULL DEFAULT false,
    resource_failures      jsonb NOT NULL DEFAULT '{}'::jsonb,
    last_error             varchar(256),
    row_version            bigint NOT NULL DEFAULT 0,
    CONSTRAINT uq_sdui_device_storage_user_device UNIQUE (user_id, device_id)
);
