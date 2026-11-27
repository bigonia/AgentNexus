ALTER TABLE sdui_business_deployment
    ADD COLUMN IF NOT EXISTS business_snapshot text NOT NULL DEFAULT '{}';
