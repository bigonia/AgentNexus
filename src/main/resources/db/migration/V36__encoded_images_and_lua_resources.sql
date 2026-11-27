-- Ordinary images use original PNG/JPEG payloads; Lua resources contain UTF-8 source.
-- Historical rows are retained for explicit cleanup/reimport; no new indexed resources can be written.
ALTER TABLE sdui_resource DROP CONSTRAINT IF EXISTS sdui_resource_type_check;
ALTER TABLE sdui_resource ADD CONSTRAINT ck_sdui_resource_current_type
    CHECK (type IN ('png', 'jpeg', 'lua_ui', 'pcm_s16le')) NOT VALID;
