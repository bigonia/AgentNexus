-- Follow-up changes must not modify the already applied V26 migration.
ALTER TABLE platform_user ADD COLUMN closed_at timestamptz;

ALTER TABLE sdui_device
    ADD CONSTRAINT fk_device_user FOREIGN KEY (user_id) REFERENCES platform_user(id);
