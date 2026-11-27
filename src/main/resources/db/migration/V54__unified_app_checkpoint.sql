-- Unified processor-wait checkpoint. Task rows still live in sdui_workflow_task (shared execution-endpoint
-- mechanism); this table is the unified run's own resume position, kept separate from workflow V2 checkpoints.
CREATE TABLE sdui_app_checkpoint (
    run_id varchar(128) PRIMARY KEY REFERENCES sdui_app_run(id),
    user_id varchar(255) NOT NULL REFERENCES platform_user(id),
    installation_id varchar(128) NOT NULL,
    operation varchar(64) NOT NULL,
    processor_id varchar(64) NOT NULL,
    processor_revision integer NOT NULL,
    step_id varchar(64) NOT NULL,
    step_index integer NOT NULL,
    context jsonb NOT NULL,
    task_id varchar(128) NOT NULL,
    state varchar(16) NOT NULL DEFAULT 'waiting',
    deadline timestamptz NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX idx_sdui_app_checkpoint_task ON sdui_app_checkpoint(task_id);
