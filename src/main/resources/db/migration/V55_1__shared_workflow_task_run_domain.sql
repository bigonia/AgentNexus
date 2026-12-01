-- V55 has already been applied. Shared processor tasks may reference either runtime, so the
-- V2-only foreign key must go and the identifiers must fit a unified app run.
ALTER TABLE sdui_workflow_task DROP CONSTRAINT IF EXISTS sdui_workflow_task_run_id_fkey;
ALTER TABLE sdui_workflow_task ALTER COLUMN run_id TYPE varchar(128);
ALTER TABLE sdui_workflow_task ALTER COLUMN workflow_id TYPE varchar(132);
ALTER TABLE sdui_workflow_task ADD COLUMN IF NOT EXISTS run_domain varchar(16) NOT NULL DEFAULT 'workflow_v2';

DO $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM pg_constraint
        WHERE conrelid = 'sdui_workflow_task'::regclass
          AND conname = 'sdui_workflow_task_run_domain_check'
    ) THEN
        ALTER TABLE sdui_workflow_task
            ADD CONSTRAINT sdui_workflow_task_run_domain_check
            CHECK (run_domain IN ('workflow_v2', 'app'));
    END IF;
END $$;
