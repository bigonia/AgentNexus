ALTER TABLE sdui_interaction_entry ADD COLUMN enabled boolean NOT NULL DEFAULT true;
ALTER TABLE sdui_interaction_entry ADD COLUMN is_default boolean NOT NULL DEFAULT false;
ALTER TABLE sdui_interaction_entry ADD COLUMN sort_order integer NOT NULL DEFAULT 0;
ALTER TABLE sdui_interaction_entry ADD COLUMN settings_revision integer NOT NULL DEFAULT 1;
ALTER TABLE sdui_interaction_request ADD COLUMN updated_at timestamptz NOT NULL DEFAULT now();
CREATE INDEX sdui_interaction_request_owner ON sdui_interaction_request(user_id, created_at DESC);
CREATE UNIQUE INDEX sdui_interaction_one_default ON sdui_interaction_entry(user_id,device_id) WHERE is_default;
