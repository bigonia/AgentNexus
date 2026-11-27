-- Keep command rejection evidence separately from later read-only device observations.
ALTER TABLE sdui_lua_deployment ADD COLUMN last_command jsonb;
