ALTER TABLE sdui_business_run
    ADD COLUMN continuation_kind varchar(32),
    ADD COLUMN continuation_values text;

CREATE INDEX idx_biz_run_external_wait
    ON sdui_business_run (device_id, deployment_id, flow_key, continuation_created_at_ms)
    WHERE status = 'running' AND continuation_kind = 'EXTERNAL_REPORT';
