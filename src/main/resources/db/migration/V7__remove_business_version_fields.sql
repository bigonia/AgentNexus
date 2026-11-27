ALTER TABLE IF EXISTS sdui_business_deployment
    DROP COLUMN IF EXISTS business_version;

ALTER TABLE IF EXISTS sdui_business_run
    DROP COLUMN IF EXISTS business_version;

ALTER TABLE IF EXISTS sdui_screen_ownership
    DROP COLUMN IF EXISTS business_version;
