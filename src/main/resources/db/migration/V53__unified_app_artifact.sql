-- Unified artifact metadata + reference retention. File bytes stay out of business definitions;
-- this records ownership, readiness, expiry and who holds a reference so reclamation can run safely.
CREATE TABLE sdui_app_artifact (
    id varchar(128) PRIMARY KEY,
    user_id varchar(255) NOT NULL REFERENCES platform_user(id),
    kind varchar(32) NOT NULL,
    mime varchar(64) NOT NULL,
    size bigint NOT NULL CHECK (size >= 0),
    hash varchar(64) NOT NULL,
    status varchar(16) NOT NULL DEFAULT 'ready',
    expires_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_sdui_app_artifact_owner ON sdui_app_artifact(user_id, created_at DESC);
CREATE INDEX idx_sdui_app_artifact_hash ON sdui_app_artifact(user_id, hash);

CREATE TABLE sdui_app_artifact_reference (
    id varchar(128) PRIMARY KEY,
    artifact_id varchar(128) NOT NULL REFERENCES sdui_app_artifact(id),
    user_id varchar(255) NOT NULL REFERENCES platform_user(id),
    holder varchar(128) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_sdui_app_artifact_ref ON sdui_app_artifact_reference(artifact_id);
