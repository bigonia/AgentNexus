CREATE TABLE sdui_resource (
    id                  varchar(36) PRIMARY KEY,
    user_id             varchar(255) NOT NULL,
    type                varchar(32) NOT NULL CHECK (type IN ('indexed_image', 'pcm_s16le')),
    current_version_id  varchar(36),
    title               varchar(200) NOT NULL,
    artist              varchar(200),
    tags                jsonb NOT NULL DEFAULT '[]'::jsonb,
    cover_resource_id   varchar(36),
    metadata_revision   bigint NOT NULL DEFAULT 1 CHECK (metadata_revision >= 1),
    archived            boolean NOT NULL DEFAULT false,
    created_at          timestamp(6) without time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at          timestamp(6) without time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    row_version         bigint NOT NULL DEFAULT 0,
    CONSTRAINT uq_sdui_resource_user_id_id UNIQUE (user_id, id)
);

CREATE TABLE sdui_resource_version (
    id                  varchar(36) PRIMARY KEY,
    user_id             varchar(255) NOT NULL,
    resource_id         varchar(36) NOT NULL,
    sha256              varchar(64) NOT NULL CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    size                bigint NOT NULL CHECK (size BETWEEN 64 AND 8388608),
    storage_key         varchar(160) NOT NULL,
    technical_metadata  jsonb NOT NULL,
    created_at          timestamp(6) without time zone NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uq_sdui_resource_version_user_id_id UNIQUE (user_id, id),
    CONSTRAINT uq_sdui_resource_version_content UNIQUE (user_id, resource_id, sha256),
    CONSTRAINT fk_sdui_resource_version_resource FOREIGN KEY (user_id, resource_id)
        REFERENCES sdui_resource (user_id, id) ON DELETE CASCADE
);

ALTER TABLE sdui_resource
    ADD CONSTRAINT fk_sdui_resource_current_version FOREIGN KEY (user_id, current_version_id)
        REFERENCES sdui_resource_version (user_id, id) DEFERRABLE INITIALLY DEFERRED;

CREATE INDEX idx_sdui_resource_active_updated ON sdui_resource (user_id, updated_at DESC)
    WHERE archived = false;
CREATE INDEX idx_sdui_resource_version_resource_created
    ON sdui_resource_version (user_id, resource_id, created_at DESC);
