CREATE TABLE sdui_workflow_v2_event (
    id varchar(64) PRIMARY KEY,
    user_id varchar(64) NOT NULL,
    workflow_id varchar(64) NOT NULL,
    device_id varchar(128) NOT NULL,
    state varchar(32) NOT NULL,
    reason text NOT NULL,
    run_id varchar(64),
    created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX sdui_workflow_v2_event_owner ON sdui_workflow_v2_event(user_id,workflow_id,created_at DESC);
