-- A deployment has one active external caller credential at a time. Rotation revokes
-- the previous credential and inserts its replacement in the same transaction.
CREATE UNIQUE INDEX IF NOT EXISTS ux_interaction_token_live_external_deployment
    ON sdui_interaction_token (deployment_id)
    WHERE domain = 'EXTERNAL' AND revoked_at IS NULL AND deployment_id IS NOT NULL;
