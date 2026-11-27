-- SDUI v2 无兼容切换：删除已经退出代码模型的旧表。
--
-- 适用条件：已部署仅含 /ws/sdui/v2 与环节模型的应用版本，且不再需要读取旧节点图、
-- 旧多 Section 页面、旧模板或旧命令历史。本脚本不可逆；执行前必须完成数据库备份。
--
-- PostgreSQL 15+。按依赖从子表到父表删除，全部在一个事务内执行。
-- 必须先完成数据库外部备份与 ops/sdui-v2-legacy-archive.sql 归档，且源表必须与归档完全一致。
-- 用法（仅确认后）：psql -X -d <database> -v confirm_cutover=true \
--   -v archive_schema=sdui_legacy_archive_YYYYMMDD -f ops/sdui-v2-cutover.sql

\set ON_ERROR_STOP on

\if :{?confirm_cutover}
\if :confirm_cutover
\echo 'SDUI v2 cutover explicitly confirmed.'
\else
\echo 'Refusing cutover: set -v confirm_cutover=true only after backup and data disposition.'
DO $$ BEGIN RAISE EXCEPTION 'cutover confirmation is false'; END $$;
\endif
\else
\echo 'Refusing cutover: pass -v confirm_cutover=true only after backup and data disposition.'
DO $$ BEGIN RAISE EXCEPTION 'cutover confirmation is missing'; END $$;
\endif

\if :{?archive_schema}
\else
\echo 'Refusing cutover: pass -v archive_schema=<verified archive schema>.'
DO $$ BEGIN RAISE EXCEPTION 'archive_schema is required'; END $$;
\endif

SELECT set_config('sdui.archive_schema', :'archive_schema', false);

-- Reuse the read-only mapping check so cutover cannot proceed merely
-- because a handful of canonical tables exist. Any missing JPA column makes
-- the preflight exit non-zero before archive locks or destructive DDL.
\set enforce_required_schema true
\ir sdui-v2-cutover-preflight.sql

-- Old-model removal is legal only after the canonical application schema was
-- bootstrapped. In particular, a successful legacy archive alone must not
-- permit dropping the old schema from a database that never received V1.
DO $$
DECLARE
    has_successful_v1 boolean;
    has_successful_v2 boolean;
BEGIN
    IF to_regclass('public.flyway_schema_history') IS NULL THEN
        RAISE EXCEPTION 'Refusing cutover: successful Flyway V1 schema alignment is required';
    END IF;
    EXECUTE 'SELECT EXISTS (SELECT 1 FROM public.flyway_schema_history '
            'WHERE version = ''1'' AND success)'
        INTO has_successful_v1;
    IF NOT has_successful_v1 THEN
        RAISE EXCEPTION 'Refusing cutover: successful Flyway V1 schema alignment is required';
    END IF;
    EXECUTE 'SELECT EXISTS (SELECT 1 FROM public.flyway_schema_history '
            'WHERE version = ''2'' AND success)'
        INTO has_successful_v2;
    IF NOT has_successful_v2 THEN
        RAISE EXCEPTION 'Refusing cutover: successful Flyway V2 idempotency migration is required';
    END IF;

    IF to_regclass('public.document_chunks') IS NULL
       OR to_regclass('public.sdui_business_definition') IS NULL
       OR to_regclass('public.sdui_business_deployment') IS NULL
       OR to_regclass('public.sdui_business_run') IS NULL
       OR to_regclass('public.sdui_screen_ownership') IS NULL THEN
        RAISE EXCEPTION 'Refusing cutover: canonical application and SDUI v2 tables are incomplete';
    END IF;
END
$$;

BEGIN;

-- Gate destructive changes on an exact, multiset comparison of every affected
-- table. This catches inserts, updates, and deletes made after the archive.
-- Lock sources and archive copies in a separate statement so the comparison
-- command starts with a fresh READ COMMITTED snapshot after source writers drain.
DO $$
DECLARE
    archive_schema text := current_setting('sdui.archive_schema');
    source_table text;
    source_exists boolean;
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
    IF archive_schema !~ '^sdui_legacy_archive_[0-9]{8}(_[0-9]+)?$'
       OR to_regnamespace(archive_schema) IS NULL
       OR to_regclass(format('%I.%I', archive_schema, '_snapshot_manifest')) IS NULL THEN
        RAISE EXCEPTION 'Invalid or incomplete SDUI legacy archive: %', archive_schema;
    END IF;

    -- SHARE conflicts with archive INSERT/UPDATE/DELETE and DDL. Keep the
    -- comparison source immutable for the duration of the cutover transaction.
    EXECUTE format('LOCK TABLE %I.%I IN SHARE MODE', archive_schema, '_snapshot_manifest');
    FOREACH source_table IN ARRAY affected_tables LOOP
        source_exists := to_regclass(format('%I.%I', 'public', source_table)) IS NOT NULL;
        IF source_exists THEN
            IF to_regclass(format('%I.%I', archive_schema, source_table)) IS NULL THEN
                RAISE EXCEPTION 'Missing archived table %.%', archive_schema, source_table;
            END IF;
            EXECUTE format('LOCK TABLE %I.%I IN ACCESS EXCLUSIVE MODE', 'public', source_table);
            EXECUTE format('LOCK TABLE %I.%I IN SHARE MODE', archive_schema, source_table);
        END IF;
    END LOOP;
END
$$;

DO $$
DECLARE
    archive_schema text := current_setting('sdui.archive_schema');
    source_table text;
    difference_rows bigint;
    source_rows bigint;
    manifest_rows bigint;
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
    IF archive_schema !~ '^sdui_legacy_archive_[0-9]{8}(_[0-9]+)?$'
       OR to_regnamespace(archive_schema) IS NULL THEN
        RAISE EXCEPTION 'Invalid or missing SDUI legacy archive schema: %', archive_schema;
    END IF;

    FOREACH source_table IN ARRAY affected_tables LOOP
        IF to_regclass(format('%I.%I', 'public', source_table)) IS NULL THEN
            CONTINUE;
        END IF;
        IF to_regclass(format('%I.%I', archive_schema, source_table)) IS NULL THEN
            RAISE EXCEPTION 'Missing archived table %.%', archive_schema, source_table;
        END IF;

        EXECUTE format(
            'SELECT count(*) FROM (' ||
            '(SELECT * FROM %I.%I EXCEPT ALL SELECT * FROM %I.%I) UNION ALL ' ||
            '(SELECT * FROM %I.%I EXCEPT ALL SELECT * FROM %I.%I)' ||
            ') AS changed_rows',
            'public', source_table, archive_schema, source_table,
            archive_schema, source_table, 'public', source_table)
            INTO difference_rows;
        IF difference_rows <> 0 THEN
            RAISE EXCEPTION 'Source table public.% changed after archive; differing rows: %',
                    source_table, difference_rows;
        END IF;

        EXECUTE format('SELECT count(*) FROM %I.%I', 'public', source_table) INTO source_rows;
        EXECUTE format('SELECT row_count FROM %I._snapshot_manifest WHERE source_table = %L',
                archive_schema, source_table) INTO manifest_rows;
        IF manifest_rows IS NULL OR manifest_rows <> source_rows THEN
            RAISE EXCEPTION 'Archive manifest mismatch for public.%: source %, manifest %',
                    source_table, source_rows, manifest_rows;
        END IF;
    END LOOP;
END
$$;

DROP TABLE IF EXISTS public.sdui_node_workflow_run_step;
DROP TABLE IF EXISTS public.sdui_node_workflow_run;
DROP TABLE IF EXISTS public.sdui_node_workflow_deployment;
DROP TABLE IF EXISTS public.sdui_node_workflow_definition;
-- 更早的状态机编排与执行历史，当前无 Java 实体、仓储或 API 消费者。
DROP TABLE IF EXISTS public.sdui_execution_state;
DROP TABLE IF EXISTS public.sdui_state_machine_deployment;
DROP TABLE IF EXISTS public.sdui_state_machine;
DROP TABLE IF EXISTS public.sdui_execution_record;
DROP TABLE IF EXISTS public.sdui_workflow_ui_context;
DROP TABLE IF EXISTS public.sdui_device_primary_ui;
DROP TABLE IF EXISTS public.sdui_ui_template;
DROP TABLE IF EXISTS public.sdui_device_command;
-- 旧的多 Section 页面模型已由业务定义中的 uis[] 取代。
DROP TABLE IF EXISTS public.sdui_page;
-- Artifact 只按设备/类型存储；这些旧节点工作流归属字段已无生产消费者。
DROP INDEX IF EXISTS public.idx_sdui_artifact_run;
ALTER TABLE IF EXISTS public.sdui_artifact DROP COLUMN IF EXISTS workflow_id;
ALTER TABLE IF EXISTS public.sdui_artifact DROP COLUMN IF EXISTS run_id;
ALTER TABLE IF EXISTS public.sdui_artifact DROP COLUMN IF EXISTS node_id;
-- 旧租户列；当前 artifact 代码只映射 user_id。旧值须由数据库备份保留以便审计。
ALTER TABLE IF EXISTS public.sdui_artifact DROP COLUMN IF EXISTS space_id;
ALTER TABLE IF EXISTS public.sdui_interaction_token DROP COLUMN IF EXISTS context_ref;
-- 旧租户列未进入当前实体映射；应用只读取 user_id。旧值须由数据库备份保留以便审计。
ALTER TABLE IF EXISTS public.sdui_device DROP COLUMN IF EXISTS space_id;
-- 旧 App/Page 与内嵌能力快照列；当前设备域用业务部署与独立能力快照表。
ALTER TABLE IF EXISTS public.sdui_device DROP COLUMN IF EXISTS current_app_id;
ALTER TABLE IF EXISTS public.sdui_device DROP COLUMN IF EXISTS current_page_id;
ALTER TABLE IF EXISTS public.sdui_device DROP COLUMN IF EXISTS capabilities_snapshot;
ALTER TABLE IF EXISTS public.sdui_device DROP COLUMN IF EXISTS capabilities_schema_version;
ALTER TABLE IF EXISTS public.sdui_device DROP COLUMN IF EXISTS capabilities_reported_at;
ALTER TABLE IF EXISTS public.sdui_device_connection_log DROP COLUMN IF EXISTS space_id;
ALTER TABLE IF EXISTS public.sdui_device_telemetry DROP COLUMN IF EXISTS space_id;

COMMIT;
