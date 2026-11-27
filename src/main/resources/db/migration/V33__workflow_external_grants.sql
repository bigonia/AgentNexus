CREATE TABLE sdui_workflow_external_grant (
    id varchar(64) PRIMARY KEY,
    workflow_id varchar(64) NOT NULL REFERENCES sdui_workflow_app(workflow_id) ON DELETE CASCADE,
    user_id varchar(64) NOT NULL,
    workflow_revision integer NOT NULL,
    token_hash varchar(64) NOT NULL UNIQUE,
    operations jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz
);
CREATE INDEX sdui_workflow_external_grant_owner ON sdui_workflow_external_grant(user_id,workflow_id);
