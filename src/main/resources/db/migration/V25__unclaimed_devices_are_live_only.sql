-- Discovery state belongs to active connections, never to the device directory.
DELETE FROM sdui_device_connection_log WHERE coalesce(trim(user_id), '') = '';
DELETE FROM sdui_device_capability_link link
WHERE NOT EXISTS (
    SELECT 1 FROM sdui_device device
    WHERE device.device_id = link.device_id AND coalesce(trim(device.user_id), '') <> ''
);
DELETE FROM sdui_device WHERE coalesce(trim(user_id), '') = '';
ALTER TABLE sdui_device DROP COLUMN claim_code, DROP COLUMN claim_code_expire_at;
