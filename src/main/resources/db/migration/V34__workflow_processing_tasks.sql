CREATE TABLE sdui_workflow_processor (
    id varchar(64) NOT NULL,
    user_id varchar(64) NOT NULL,
    revision integer NOT NULL DEFAULT 1,
    name varchar(120) NOT NULL,
    input_schema jsonb NOT NULL,
    output_schema jsonb NOT NULL,
    retry_safe boolean NOT NULL DEFAULT false,
    enabled boolean NOT NULL DEFAULT true,
    updated_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(user_id,id)
);
CREATE TABLE sdui_workflow_worker (
    id varchar(64) PRIMARY KEY,
    user_id varchar(64) NOT NULL,
    processor_id varchar(64) NOT NULL,
    processor_revision integer NOT NULL,
    name varchar(120) NOT NULL,
    token_hash varchar(64) NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz,
    last_seen_at timestamptz,
    FOREIGN KEY(user_id,processor_id) REFERENCES sdui_workflow_processor(user_id,id)
);
CREATE TABLE sdui_workflow_task (
    id varchar(64) PRIMARY KEY,
    user_id varchar(64) NOT NULL,
    run_id varchar(64) NOT NULL REFERENCES sdui_workflow_v2_run(id),
    workflow_id varchar(64) NOT NULL,
    trace_index integer NOT NULL,
    processor_id varchar(64) NOT NULL,
    processor_revision integer NOT NULL,
    input jsonb NOT NULL,
    output_schema jsonb NOT NULL,
    retry_safe boolean NOT NULL,
    state varchar(32) NOT NULL DEFAULT 'pending',
    output jsonb,
    reason varchar(500) NOT NULL DEFAULT '',
    worker_id varchar(64),
    lease_token varchar(64),
    lease_until timestamptz,
    attempts integer NOT NULL DEFAULT 0,
    expires_at timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE(run_id,trace_index)
);
CREATE INDEX sdui_workflow_task_claim ON sdui_workflow_task(user_id,processor_id,processor_revision,created_at) WHERE state='pending';
CREATE TABLE sdui_workflow_checkpoint (
    run_id varchar(64) PRIMARY KEY REFERENCES sdui_workflow_v2_run(id),
    user_id varchar(64) NOT NULL,
    workflow_id varchar(64) NOT NULL,
    task_id varchar(64) NOT NULL REFERENCES sdui_workflow_task(id),
    snapshot jsonb NOT NULL,
    state varchar(32) NOT NULL DEFAULT 'waiting',
    manual_resume boolean NOT NULL DEFAULT false,
    expires_at timestamptz NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX sdui_workflow_checkpoint_ready ON sdui_workflow_checkpoint(state,updated_at);
