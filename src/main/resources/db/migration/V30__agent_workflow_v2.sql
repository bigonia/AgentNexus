CREATE TABLE sdui_workflow_v2 (
    id varchar(64) PRIMARY KEY,
    user_id varchar(64) NOT NULL,
    revision integer NOT NULL,
    definition jsonb NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX sdui_workflow_v2_owner ON sdui_workflow_v2(user_id, updated_at DESC);
CREATE TABLE sdui_workflow_v2_revision (
    workflow_id varchar(64) NOT NULL REFERENCES sdui_workflow_v2(id) ON DELETE CASCADE,
    revision integer NOT NULL,
    definition jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(workflow_id, revision)
);
CREATE TABLE sdui_workflow_v2_run (
    id varchar(64) PRIMARY KEY,
    workflow_id varchar(64) NOT NULL,
    user_id varchar(64) NOT NULL,
    revision integer NOT NULL,
    request_id varchar(128) NOT NULL,
    request jsonb NOT NULL,
    result jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(user_id, workflow_id, request_id)
);
CREATE INDEX sdui_workflow_v2_run_owner ON sdui_workflow_v2_run(user_id, created_at DESC);
