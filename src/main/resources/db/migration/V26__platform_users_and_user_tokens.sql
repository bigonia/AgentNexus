CREATE TABLE platform_user (
    id varchar(255) PRIMARY KEY,
    name varchar(100) NOT NULL,
    enabled boolean NOT NULL DEFAULT true,
    created_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at timestamptz NOT NULL DEFAULT CURRENT_TIMESTAMP
);

-- Preserve existing resource ownership; these identities do not acquire platform login access.
INSERT INTO platform_user(id, name)
SELECT user_id, left(user_id, 100) FROM (
    SELECT user_id FROM sdui_agent_token
    UNION SELECT user_id FROM sdui_device
) owners WHERE user_id IS NOT NULL AND trim(user_id) <> '';

ALTER TABLE sdui_agent_token
    ADD COLUMN name varchar(100) NOT NULL DEFAULT 'Agent',
    ADD COLUMN expires_at timestamptz,
    ADD COLUMN revoked_at timestamptz,
    ADD COLUMN last_used_at timestamptz,
    ADD CONSTRAINT fk_agent_token_user FOREIGN KEY (user_id) REFERENCES platform_user(id);

CREATE INDEX idx_device_owner ON sdui_device(user_id);

-- Hashed receipts let the same user recover a successful claim after a lost response.
CREATE TABLE sdui_device_claim_receipt (
    user_id varchar(255) NOT NULL REFERENCES platform_user(id),
    code_hash varchar(64) NOT NULL,
    device_id varchar(64) NOT NULL,
    PRIMARY KEY(user_id, code_hash)
);
CREATE INDEX idx_device_claim_receipt_device ON sdui_device_claim_receipt(device_id);
