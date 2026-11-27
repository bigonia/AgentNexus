DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM sdui_business_run
        WHERE invocation_id IS NOT NULL
        GROUP BY device_id, invocation_id
        HAVING COUNT(*) > 1
    ) THEN
        RAISE EXCEPTION 'duplicate (device_id, invocation_id) business runs exist; resolve duplicates before V2 migration';
    END IF;
END
$$;

CREATE UNIQUE INDEX IF NOT EXISTS uq_biz_run_device_invocation
    ON sdui_business_run (device_id, invocation_id)
    WHERE invocation_id IS NOT NULL;
