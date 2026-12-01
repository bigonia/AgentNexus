-- Frozen terminal configuration and continuation routes, restored without reading a newer draft.
ALTER TABLE sdui_app_install_device ADD COLUMN projection jsonb;
CREATE INDEX idx_app_install_device_lookup ON sdui_app_install_device(device_id, installation_id);

ALTER TABLE sdui_app_run ADD COLUMN execution_context jsonb NOT NULL DEFAULT '{}'::jsonb;
