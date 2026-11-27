-- SDUI v2 cutover 的只读预检，不执行任何 DDL/DML。
-- 用法：psql -X -d <database> -v ON_ERROR_STOP=1 -f ops/sdui-v2-cutover-preflight.sql

SELECT to_regclass('public.flyway_schema_history') IS NOT NULL AS flyway_history_exists,
       CASE WHEN to_regclass('public.flyway_schema_history') IS NULL THEN false
            ELSE (xpath('/row/v1_success/text()', query_to_xml(
                'SELECT EXISTS (SELECT 1 FROM public.flyway_schema_history '
                'WHERE version = ''1'' AND success) AS v1_success',
                false, true, '')))[1]::text::boolean
       END AS flyway_v1_succeeded,
       to_regclass('public.document_chunks') IS NOT NULL AS document_chunks_exists,
       to_regclass('public.sdui_business_definition') IS NOT NULL AS business_definition_exists,
       to_regclass('public.sdui_business_deployment') IS NOT NULL AS business_deployment_exists,
       to_regclass('public.sdui_business_run') IS NOT NULL AS business_run_exists,
       to_regclass('public.sdui_screen_ownership') IS NOT NULL AS screen_ownership_exists;

WITH target_tables(table_name) AS (
    VALUES
        ('sdui_node_workflow_run_step'),
        ('sdui_node_workflow_run'),
        ('sdui_node_workflow_deployment'),
        ('sdui_node_workflow_definition'),
        ('sdui_execution_state'),
        ('sdui_state_machine_deployment'),
        ('sdui_state_machine'),
        ('sdui_execution_record'),
        ('sdui_workflow_ui_context'),
        ('sdui_device_primary_ui'),
        ('sdui_ui_template'),
        ('sdui_device_command'),
        ('sdui_page')
)
SELECT table_name,
       CASE WHEN to_regclass(format('%I.%I', 'public', table_name)) IS NULL THEN NULL
            ELSE (xpath('/row/row_count/text()',
                  query_to_xml(format('SELECT count(*) AS row_count FROM %I.%I', 'public', table_name),
                               false, true, '')))[1]::text::bigint
       END AS exact_rows_to_drop
FROM target_tables
ORDER BY table_name;

WITH target_columns(table_name, column_name) AS (
    VALUES
        ('sdui_artifact', 'workflow_id'),
        ('sdui_artifact', 'run_id'),
        ('sdui_artifact', 'node_id'),
        ('sdui_artifact', 'space_id'),
        ('sdui_interaction_token', 'context_ref'),
        ('sdui_device', 'space_id'),
        ('sdui_device', 'current_app_id'),
        ('sdui_device', 'current_page_id'),
        ('sdui_device', 'capabilities_snapshot'),
        ('sdui_device', 'capabilities_schema_version'),
        ('sdui_device', 'capabilities_reported_at'),
        ('sdui_device_connection_log', 'space_id'),
        ('sdui_device_telemetry', 'space_id')
)
SELECT table_name,
       column_name,
       EXISTS (
           SELECT 1
           FROM information_schema.columns c
           WHERE c.table_schema = 'public'
             AND c.table_name = target_columns.table_name
             AND c.column_name = target_columns.column_name
       ) AS exists_in_public,
       CASE WHEN EXISTS (
           SELECT 1
           FROM information_schema.columns c
           WHERE c.table_schema = 'public'
             AND c.table_name = target_columns.table_name
             AND c.column_name = target_columns.column_name
       ) THEN (
           xpath('/row/non_null_rows/text()',
               query_to_xml(format(
                   'SELECT count(*) AS non_null_rows FROM %I.%I WHERE %I IS NOT NULL',
                   'public', target_columns.table_name, target_columns.column_name),
                   false, true, ''))
       )[1]::text::bigint END AS non_null_rows
FROM target_columns
ORDER BY table_name, column_name;

-- 当前生产所有 @Entity 映射所需的表/列。若这里出现缺失，不应继续删旧表/列。
-- 映射名与命名策略变化时，应同步更新此只读清单。
WITH required_columns(table_name, column_name) AS (
    VALUES
        ('ai_agents', 'agent_id'),
        ('ai_agents', 'user_id'),
        ('ai_agents', 'name'),
        ('ai_agents', 'model_name'),
        ('ai_agents', 'system_prompt'),
        ('ai_agents', 'tool_names'),
        ('ai_agents', 'provider_ids'),
        ('ai_agents', 'tool_ids'),
        ('ai_agents', 'advisors'),
        ('ai_conversations', 'id'),
        ('ai_conversations', 'user_id'),
        ('ai_conversations', 'title'),
        ('ai_conversations', 'created_at'),
        ('ai_conversations', 'updated_at'),
        ('ai_mcp_connections', 'connection_id'),
        ('ai_mcp_connections', 'user_id'),
        ('ai_mcp_connections', 'name'),
        ('ai_mcp_connections', 'transport_type'),
        ('ai_mcp_connections', 'enabled'),
        ('ai_mcp_connections', 'request_timeout_seconds'),
        ('ai_mcp_connections', 'command'),
        ('ai_mcp_connections', 'args'),
        ('ai_mcp_connections', 'env_vars'),
        ('ai_mcp_connections', 'base_url'),
        ('ai_mcp_connections', 'sse_endpoint'),
        ('ai_mcp_connections', 'headers'),
        ('document_chunks', 'id'),
        ('document_chunks', 'content'),
        ('document_chunks', 'metadata'),
        ('document_chunks', 'embedding'),
        ('sdui_artifact', 'artifact_id'),
        ('sdui_artifact', 'user_id'),
        ('sdui_artifact', 'device_id'),
        ('sdui_artifact', 'type'),
        ('sdui_artifact', 'mime_type'),
        ('sdui_artifact', 'metadata'),
        ('sdui_artifact', 'blob'),
        ('sdui_artifact', 'created_at'),
        ('sdui_business_definition', 'id'),
        ('sdui_business_definition', 'user_id'),
        ('sdui_business_definition', 'name'),
        ('sdui_business_definition', 'status'),
        ('sdui_business_definition', 'version'),
        ('sdui_business_definition', 'definition'),
        ('sdui_business_definition', 'source'),
        ('sdui_business_definition', 'created_at'),
        ('sdui_business_definition', 'updated_at'),
        ('sdui_business_deployment', 'id'),
        ('sdui_business_deployment', 'user_id'),
        ('sdui_business_deployment', 'business_id'),
        ('sdui_business_deployment', 'business_version'),
        ('sdui_business_deployment', 'status'),
        ('sdui_business_deployment', 'slot_bindings'),
        ('sdui_business_deployment', 'business_snapshot'),
        ('sdui_business_deployment', 'frozen_plans'),
        ('sdui_business_deployment', 'device_statuses'),
        ('sdui_business_deployment', 'deployed_at'),
        ('sdui_business_deployment', 'stopped_at'),
        ('sdui_business_primary_view', 'device_id'),
        ('sdui_business_primary_view', 'user_id'),
        ('sdui_business_primary_view', 'section'),
        ('sdui_business_primary_view', 'scene_id'),
        ('sdui_business_primary_view', 'updated_at'),
        ('sdui_business_run', 'id'),
        ('sdui_business_run', 'user_id'),
        ('sdui_business_run', 'business_id'),
        ('sdui_business_run', 'deployment_id'),
        ('sdui_business_run', 'business_version'),
        ('sdui_business_run', 'device_id'),
        ('sdui_business_run', 'flow_key'),
        ('sdui_business_run', 'trigger_source'),
        ('sdui_business_run', 'invocation_id'),
        ('sdui_business_run', 'status'),
        ('sdui_business_run', 'stopped_at_index'),
        ('sdui_business_run', 'stopped_at_action'),
        ('sdui_business_run', 'error'),
        ('sdui_business_run', 'step_summaries'),
        ('sdui_business_run', 'started_at'),
        ('sdui_business_run', 'completed_at'),
        ('sdui_capability_snapshot', 'kind'),
        ('sdui_capability_snapshot', 'hash'),
        ('sdui_capability_snapshot', 'raw_schema'),
        ('sdui_capability_snapshot', 'captured_at'),
        ('sdui_device', 'device_id'),
        ('sdui_device', 'user_id'),
        ('sdui_device', 'name'),
        ('sdui_device', 'status'),
        ('sdui_device', 'last_seen_at'),
        ('sdui_device', 'connected_at'),
        ('sdui_device', 'session_id'),
        ('sdui_device', 'connection_count'),
        ('sdui_device', 'total_uptimes'),
        ('sdui_device', 'registration_status'),
        ('sdui_device', 'claimed_at'),
        ('sdui_device', 'notes'),
        ('sdui_device', 'created_at'),
        ('sdui_device', 'updated_at'),
        ('sdui_device_connection_log', 'id'),
        ('sdui_device_connection_log', 'user_id'),
        ('sdui_device_connection_log', 'device_id'),
        ('sdui_device_connection_log', 'event_type'),
        ('sdui_device_connection_log', 'session_id'),
        ('sdui_device_connection_log', 'ip_address'),
        ('sdui_device_connection_log', 'disconnect_reason'),
        ('sdui_device_connection_log', 'event_at'),
        ('sdui_device_connection_log', 'created_at'),
        ('sdui_device_telemetry', 'id'),
        ('sdui_device_telemetry', 'user_id'),
        ('sdui_device_telemetry', 'device_id'),
        ('sdui_device_telemetry', 'wifi_rssi'),
        ('sdui_device_telemetry', 'ip'),
        ('sdui_device_telemetry', 'temperature'),
        ('sdui_device_telemetry', 'free_heap_internal'),
        ('sdui_device_telemetry', 'largest_heap_internal'),
        ('sdui_device_telemetry', 'free_heap_dma'),
        ('sdui_device_telemetry', 'largest_heap_dma'),
        ('sdui_device_telemetry', 'free_heap_psram'),
        ('sdui_device_telemetry', 'largest_heap_psram'),
        ('sdui_device_telemetry', 'free_heap_total'),
        ('sdui_device_telemetry', 'frag_internal_pct'),
        ('sdui_device_telemetry', 'frag_dma_pct'),
        ('sdui_device_telemetry', 'frag_psram_pct'),
        ('sdui_device_telemetry', 'uptimes'),
        ('sdui_device_telemetry', 'power_supported'),
        ('sdui_device_telemetry', 'battery_mv'),
        ('sdui_device_telemetry', 'battery_pct'),
        ('sdui_device_telemetry', 'charging'),
        ('sdui_device_telemetry', 'ext_power_present'),
        ('sdui_device_telemetry', 'ext_power_ctrl'),
        ('sdui_device_telemetry', 'ext_power_on'),
        ('sdui_device_telemetry', 'created_at'),
        ('sdui_interaction_token', 'token'),
        ('sdui_interaction_token', 'domain'),
        ('sdui_interaction_token', 'device_id'),
        ('sdui_interaction_token', 'trigger_id'),
        ('sdui_interaction_token', 'deployment_id'),
        ('sdui_interaction_token', 'flow_key'),
        ('sdui_interaction_token', 'issued_at'),
        ('sdui_interaction_token', 'revoked_at'),
        ('sdui_screen_ownership', 'device_id'),
        ('sdui_screen_ownership', 'user_id'),
        ('sdui_screen_ownership', 'business_id'),
        ('sdui_screen_ownership', 'deployment_id'),
        ('sdui_screen_ownership', 'business_version'),
        ('sdui_screen_ownership', 'flow_key'),
        ('sdui_screen_ownership', 'trigger_source'),
        ('sdui_screen_ownership', 'triggered_at')
), mapping_status AS (
    SELECT r.table_name,
           r.column_name,
           CASE WHEN to_regclass(format('%I.%I', 'public', r.table_name)) IS NULL
                THEN 'MISSING_TABLE'
                WHEN c.column_name IS NULL THEN 'MISSING_COLUMN'
                ELSE 'PRESENT'
           END AS status
    FROM required_columns r
    LEFT JOIN information_schema.columns c
      ON c.table_schema = 'public'
     AND c.table_name = r.table_name
     AND c.column_name = r.column_name
)
SELECT count(*) FILTER (WHERE status <> 'PRESENT') AS missing_mapping_count,
       coalesce(json_agg(json_build_object(
           'table', table_name, 'column', column_name, 'status', status)
           ORDER BY table_name, column_name) FILTER (WHERE status <> 'PRESENT'), '[]'::json)
           AS missing_required_mappings,
       (count(*) FILTER (WHERE status <> 'PRESENT') = 0)::text AS required_schema_gate
FROM mapping_status;
\gset
SELECT :'missing_mapping_count'::integer AS missing_required_mapping_count,
       :'missing_required_mappings'::json AS missing_required_mappings;
\if :{?enforce_required_schema}
\if :enforce_required_schema
\if :required_schema_gate
\else
\echo 'Refusing operation: required application table/column mapping is incomplete.'
DO $$ BEGIN RAISE EXCEPTION 'required application schema is incomplete'; END $$;
\endif
\endif
\endif

SELECT 'idx_sdui_artifact_device_type_created' AS index_name,
       to_regclass('public.idx_sdui_artifact_device_type_created') IS NOT NULL AS exists_in_public;

SELECT 'document_chunks_embedding_hnsw_idx' AS index_name,
       to_regclass('public.document_chunks_embedding_hnsw_idx') IS NOT NULL AS exists_in_public;

SELECT EXISTS (
    SELECT 1
    FROM pg_index i
    JOIN pg_class index_class ON index_class.oid = i.indexrelid
    JOIN pg_namespace index_schema ON index_schema.oid = index_class.relnamespace
    JOIN pg_class table_class ON table_class.oid = i.indrelid
    JOIN pg_namespace table_schema ON table_schema.oid = table_class.relnamespace
    JOIN pg_am access_method ON access_method.oid = index_class.relam
    WHERE index_schema.nspname = 'public'
      AND index_class.relname = 'uq_biz_run_device_invocation'
      AND table_schema.nspname = 'public'
      AND table_class.relname = 'sdui_business_run'
      AND access_method.amname = 'btree'
      AND i.indisunique AND i.indisvalid AND i.indisready
      AND i.indnkeyatts = 2
      AND ARRAY(
          SELECT attribute.attname::text
          FROM unnest(i.indkey) WITH ORDINALITY AS key_column(attnum, ordinality)
          JOIN pg_attribute attribute
            ON attribute.attrelid = i.indrelid
           AND attribute.attnum = key_column.attnum
          WHERE key_column.ordinality <= i.indnkeyatts
          ORDER BY key_column.ordinality
      ) = ARRAY['device_id', 'invocation_id']::text[]
      AND pg_get_expr(i.indpred, i.indrelid)
          IN ('(invocation_id IS NOT NULL)', 'invocation_id IS NOT NULL')
) AS v2_invocation_index_valid
\gset
SELECT :'v2_invocation_index_valid'::boolean AS v2_invocation_index_valid;
\if :{?enforce_required_schema}
\if :enforce_required_schema
\if :v2_invocation_index_valid
\else
\echo 'Refusing operation: Flyway V2 invocation uniqueness index is missing or malformed.'
DO $$ BEGIN RAISE EXCEPTION 'valid Flyway V2 invocation uniqueness index is required'; END $$;
\endif
\endif
\endif

SELECT CASE
         WHEN to_regclass('public.flyway_schema_history') IS NULL THEN false
         ELSE (xpath('/row/v2_success/text()', query_to_xml(
             'SELECT EXISTS (SELECT 1 FROM public.flyway_schema_history '
             'WHERE version = ''2'' AND success) AS v2_success',
             false, true, '')))[1]::text::boolean
       END AS flyway_v2_succeeded;

WITH affected_tables(table_name) AS (
    VALUES
        ('sdui_node_workflow_run_step'),
        ('sdui_node_workflow_run'),
        ('sdui_node_workflow_deployment'),
        ('sdui_node_workflow_definition'),
        ('sdui_execution_state'),
        ('sdui_state_machine_deployment'),
        ('sdui_state_machine'),
        ('sdui_execution_record'),
        ('sdui_workflow_ui_context'),
        ('sdui_device_primary_ui'),
        ('sdui_ui_template'),
        ('sdui_device_command'),
        ('sdui_page'),
        ('sdui_artifact'),
        ('sdui_interaction_token'),
        ('sdui_device'),
        ('sdui_device_connection_log'),
        ('sdui_device_telemetry')
), affected_oids AS (
    SELECT to_regclass(format('%I.%I', 'public', table_name)) AS oid
    FROM affected_tables
)
SELECT count(*) AS foreign_keys_touching_cutover_tables_or_columns,
       coalesce(json_agg(json_build_object(
           'constraint', c.conname,
           'from', c.conrelid::regclass::text,
           'to', c.confrelid::regclass::text
       )), '[]'::json) AS foreign_keys
FROM pg_constraint c
WHERE c.contype = 'f'
  AND (c.conrelid IN (SELECT oid FROM affected_oids WHERE oid IS NOT NULL)
       OR c.confrelid IN (SELECT oid FROM affected_oids WHERE oid IS NOT NULL));
