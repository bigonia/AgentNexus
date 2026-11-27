-- Run only with the backend stopped and a database backup available.
-- Preserve business definitions, templates, pages and the material catalog.
BEGIN;
CREATE TEMP TABLE preserved_business_ids ON COMMIT DROP AS
    SELECT id FROM sdui_business_definition;
DO $$
DECLARE tables text;
BEGIN
    SELECT string_agg(format('%I.%I', schemaname, tablename), ', ')
    INTO tables FROM pg_tables
    WHERE schemaname = 'public'
      AND (tablename LIKE 'sdui\_%' ESCAPE '\' OR tablename = 'platform_user')
      AND tablename NOT IN ('sdui_business_definition', 'sdui_node_workflow_definition',
          'sdui_state_machine', 'sdui_ui_template', 'sdui_page', 'sdui_resource', 'sdui_resource_file_cleanup');
    EXECUTE 'TRUNCATE TABLE ' || tables || ' RESTART IDENTITY';
END $$;
-- Old resource users are gone; keep preserved definitions and media visible to the administrator.
UPDATE sdui_business_definition SET user_id = 'admin';
UPDATE sdui_resource SET user_id = 'admin';
DO $$
BEGIN
    IF EXISTS (SELECT id FROM preserved_business_ids EXCEPT SELECT id FROM sdui_business_definition)
        OR (SELECT count(*) FROM preserved_business_ids) <> (SELECT count(*) FROM sdui_business_definition) THEN
        RAISE EXCEPTION 'Business definitions changed during runtime cleanup';
    END IF;
END $$;
COMMIT;
