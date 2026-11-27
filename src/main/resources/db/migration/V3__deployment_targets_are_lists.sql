-- Replace the former scalar target slot with the canonical target device collection.
UPDATE sdui_business_deployment
SET slot_bindings = jsonb_build_object(
        'local', bindings -> 'local',
        'targets', CASE
            WHEN bindings ? 'target' AND bindings -> 'target' IS NOT NULL
                 AND bindings -> 'target' <> 'null'::jsonb
                THEN jsonb_build_array(bindings -> 'target')
            ELSE '[]'::jsonb
        END
    )::text
FROM (SELECT id, slot_bindings::jsonb AS bindings FROM sdui_business_deployment) old
WHERE sdui_business_deployment.id = old.id
  AND NOT (old.bindings ? 'targets');
