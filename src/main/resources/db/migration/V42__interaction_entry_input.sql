ALTER TABLE sdui_interaction_entry ADD COLUMN input jsonb NOT NULL DEFAULT '{}'::jsonb;
