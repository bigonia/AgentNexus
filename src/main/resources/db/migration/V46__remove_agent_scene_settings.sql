-- Agent commands no longer install a business page or own a control session.
-- Keep actual business order, default preference and navigation settings.
UPDATE sdui_terminal_scene_config
SET settings = jsonb_set(settings::jsonb - 'agentName', '{order}',
    COALESCE((SELECT jsonb_agg(item ORDER BY position)
              FROM jsonb_array_elements(COALESCE(settings::jsonb->'order', '[]'::jsonb))
                   WITH ORDINALITY AS entries(item, position)
              WHERE item <> '"agent"'::jsonb), '[]'::jsonb))::text;
