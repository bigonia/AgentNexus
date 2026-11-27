ALTER TABLE sdui_artifact
    ADD COLUMN capture_session_id varchar(64);

CREATE INDEX idx_sdui_artifact_capture_session
    ON sdui_artifact (device_id, capture_session_id)
    WHERE capture_session_id IS NOT NULL;
