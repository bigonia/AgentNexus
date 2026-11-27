CREATE TABLE sdui_workflow_app (
    workflow_id varchar(64) PRIMARY KEY REFERENCES sdui_workflow_v2(id) ON DELETE CASCADE,
    user_id varchar(64) NOT NULL,
    device_id varchar(64) NOT NULL,
    workflow_revision integer NOT NULL,
    definition jsonb NOT NULL,
    enabled boolean NOT NULL DEFAULT true,
    is_default boolean NOT NULL DEFAULT false,
    sort_order integer NOT NULL DEFAULT 0,
    revision integer NOT NULL DEFAULT 1,
    created_by varchar(160) NOT NULL,
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX sdui_workflow_app_device ON sdui_workflow_app(user_id,device_id,sort_order,workflow_id);
CREATE UNIQUE INDEX sdui_workflow_app_default ON sdui_workflow_app(user_id,device_id) WHERE is_default;
