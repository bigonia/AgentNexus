-- Preserve the recorded stopping fact when an earlier failure path omitted its summary.
-- A null target means the history does not establish that the action reached a device.
UPDATE sdui_business_run
SET step_summaries = (
    step_summaries::jsonb || jsonb_build_object(
        stopped_at_index::text,
        jsonb_build_object(
            'index', stopped_at_index,
            'action', stopped_at_action,
            'target', NULL,
            'status', 'failed',
            'detail', jsonb_build_object('recoveredFromRun', true),
            'error', error
        )
    )
)::text
WHERE status = 'failed'
  AND stopped_at_index IS NOT NULL
  AND stopped_at_action IS NOT NULL
  AND NOT (step_summaries::jsonb ? stopped_at_index::text);
