CREATE TABLE sdui_app_external_grant (
    id varchar(128) PRIMARY KEY,
    user_id varchar(255) NOT NULL REFERENCES platform_user(id),
    installation_id varchar(128) NOT NULL REFERENCES sdui_app_installation(id),
    revision integer NOT NULL,
    token_hash varchar(64) NOT NULL UNIQUE,
    entries jsonb NOT NULL CHECK (jsonb_typeof(entries)='array'),
    allow_artifacts boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT now(),
    expires_at timestamptz NOT NULL,
    revoked_at timestamptz
);
CREATE INDEX idx_app_external_grant_installation ON sdui_app_external_grant(user_id,installation_id);
CREATE TABLE sdui_app_external_request (
    grant_id varchar(128) NOT NULL REFERENCES sdui_app_external_grant(id),
    request_id varchar(128) NOT NULL,
    entry_id varchar(128) NOT NULL,
    input jsonb NOT NULL,
    run_id varchar(128) REFERENCES sdui_app_run(id),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY(grant_id,request_id)
);
CREATE TABLE sdui_app_external_artifact (
    grant_id varchar(128) NOT NULL REFERENCES sdui_app_external_grant(id),
    artifact_id varchar(128) NOT NULL REFERENCES sdui_app_artifact(id) ON DELETE CASCADE,
    PRIMARY KEY(grant_id,artifact_id)
);
DELETE FROM sdui_app_artifact_reference a USING sdui_app_artifact_reference b
WHERE a.user_id=b.user_id AND a.artifact_id=b.artifact_id AND a.holder=b.holder AND a.id>b.id;
CREATE UNIQUE INDEX idx_app_artifact_holder ON sdui_app_artifact_reference(user_id,artifact_id,holder);
ALTER TABLE sdui_terminal_scene_config ADD COLUMN home_installation_id varchar(128)
    REFERENCES sdui_app_installation(id);
ALTER TABLE sdui_app_install_device ADD COLUMN restorable boolean NOT NULL DEFAULT false;
UPDATE sdui_app_install_device SET restorable=true WHERE projection IS NOT NULL AND status='ready';
-- Retire pending legacy execution; keep historical rows for inspection and cleanup.
UPDATE sdui_workflow_task SET state='cancelled',reason='旧编排入口已退出，未自动重放',updated_at=now()
WHERE run_domain='workflow_v2' AND state IN ('pending','leased');
UPDATE sdui_workflow_checkpoint SET state='cancelled',updated_at=now()
WHERE state IN ('waiting','ready','resuming');
