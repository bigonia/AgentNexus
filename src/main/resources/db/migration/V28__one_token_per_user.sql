-- A user has one credential; resetting replaces it instead of adding another.
ALTER TABLE sdui_agent_token ADD CONSTRAINT uq_agent_token_user UNIQUE (user_id);
