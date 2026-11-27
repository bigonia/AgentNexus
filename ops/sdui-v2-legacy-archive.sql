-- Copy every table touched by the destructive SDUI v2 cutover into a new,
-- in-database archive schema. This is an additional recovery aid, not a
-- substitute for a verified pg_dump/backup stored outside this database.
--
-- Choose a unique schema name, e.g. sdui_legacy_archive_20260925:
-- psql -X -d <database> -v ON_ERROR_STOP=1 \
--   -v archive_schema=sdui_legacy_archive_YYYYMMDD -f ops/sdui-v2-legacy-archive.sql

\set ON_ERROR_STOP on

\if :{?archive_schema}
\else
\echo 'Refusing archive: pass -v archive_schema=sdui_legacy_archive_YYYYMMDD.'
DO $$ BEGIN RAISE EXCEPTION 'archive_schema is required'; END $$;
\endif

SELECT set_config('sdui.archive_schema', :'archive_schema', false);

BEGIN;
SET TRANSACTION ISOLATION LEVEL REPEATABLE READ;

DO $$
DECLARE
    archive_schema text := current_setting('sdui.archive_schema');
    source_table text;
    source_rows bigint;
    archived_rows bigint;
    affected_tables text[] := ARRAY[
        'sdui_node_workflow_run_step',
        'sdui_node_workflow_run',
        'sdui_node_workflow_deployment',
        'sdui_node_workflow_definition',
        'sdui_execution_state',
        'sdui_state_machine_deployment',
        'sdui_state_machine',
        'sdui_execution_record',
        'sdui_workflow_ui_context',
        'sdui_device_primary_ui',
        'sdui_ui_template',
        'sdui_device_command',
        'sdui_page',
        'sdui_artifact',
        'sdui_interaction_token',
        'sdui_device',
        'sdui_device_connection_log',
        'sdui_device_telemetry'
    ];
BEGIN
    IF archive_schema !~ '^sdui_legacy_archive_[0-9]{8}(_[0-9]+)?$' THEN
        RAISE EXCEPTION 'Invalid archive schema name: %', archive_schema;
    END IF;
    IF to_regnamespace(archive_schema) IS NOT NULL THEN
        RAISE EXCEPTION 'Archive schema already exists; refusing to overwrite: %', archive_schema;
    END IF;

    EXECUTE format('CREATE SCHEMA %I', archive_schema);
    EXECUTE format(
        'CREATE TABLE %I._snapshot_manifest (' ||
        'source_table text PRIMARY KEY, row_count bigint NOT NULL, archived_at timestamptz NOT NULL, database_name text NOT NULL)',
        archive_schema);

    FOREACH source_table IN ARRAY affected_tables LOOP
        IF to_regclass(format('%I.%I', 'public', source_table)) IS NULL THEN
            CONTINUE;
        END IF;

        -- Copy column layout only: do not copy defaults or indexes that could
        -- mutate source sequences or accidentally make the archive writable.
        EXECUTE format('CREATE TABLE %I.%I (LIKE public.%I)',
                archive_schema, source_table, source_table);
        EXECUTE format('INSERT INTO %I.%I OVERRIDING SYSTEM VALUE SELECT * FROM public.%I',
                archive_schema, source_table, source_table);
        EXECUTE format('SELECT count(*) FROM public.%I', source_table) INTO source_rows;
        EXECUTE format('SELECT count(*) FROM %I.%I', archive_schema, source_table) INTO archived_rows;
        IF source_rows <> archived_rows THEN
            RAISE EXCEPTION 'Archive row count mismatch for %: source %, archive %',
                    source_table, source_rows, archived_rows;
        END IF;
        EXECUTE format(
            'INSERT INTO %I._snapshot_manifest(source_table,row_count,archived_at,database_name) ' ||
            'VALUES (%L,%s,clock_timestamp(),current_database())',
            archive_schema, source_table, source_rows);
    END LOOP;
END
$$;

COMMIT;

SELECT format('SELECT source_table,row_count,archived_at,database_name FROM %I._snapshot_manifest ORDER BY source_table',
              current_setting('sdui.archive_schema')) \gexec
