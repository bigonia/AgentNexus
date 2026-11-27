ALTER TABLE sdui_business_run
    ADD COLUMN continuation_position integer,
    ADD COLUMN continuation_created_at_ms bigint;

CREATE INDEX idx_biz_run_continuation
    ON sdui_business_run (device_id, deployment_id, flow_key, started_at DESC)
    WHERE status = 'running' AND continuation_position IS NOT NULL;
