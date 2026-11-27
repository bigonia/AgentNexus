-- The persisted page order is the only primary-page choice, for both console and terminal.
-- Entry is derived: no configured page -> selector; otherwise restore the available primary page.
UPDATE sdui_terminal_scene_config
SET settings = (settings::jsonb - 'defaultEntry')::text,
    updated_at = CURRENT_TIMESTAMP
WHERE settings::jsonb ? 'defaultEntry';
