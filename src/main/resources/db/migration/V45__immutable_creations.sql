CREATE TABLE sdui_creation (
    id varchar(36) PRIMARY KEY,
    user_id varchar(255) NOT NULL,
    request_id varchar(128) NOT NULL,
    kind varchar(32) NOT NULL CHECK (kind IN ('canvas', 'light_sequence')),
    title varchar(200) NOT NULL,
    sha256 varchar(64) NOT NULL,
    derived_from varchar(36) REFERENCES sdui_creation(id),
    content jsonb NOT NULL,
    created_at timestamptz NOT NULL,
    CONSTRAINT uk_sdui_creation_request UNIQUE (user_id, request_id)
);
CREATE INDEX idx_sdui_creation_catalog ON sdui_creation(user_id, created_at DESC, id DESC);
CREATE INDEX idx_sdui_creation_kind ON sdui_creation(user_id, kind, created_at DESC, id DESC);
