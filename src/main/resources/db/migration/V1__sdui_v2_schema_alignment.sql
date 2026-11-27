-- Canonical bootstrap for the current application schema.
-- Existing non-empty databases are baselined at 0; IF NOT EXISTS preserves
-- their data and creates only missing objects. Hibernate validates mappings.

CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE IF NOT EXISTS ai_agents (
    agent_id      varchar(255) PRIMARY KEY,
    advisors      text,
    model_name    varchar(255) NOT NULL,
    name          varchar(255) NOT NULL,
    provider_ids  text,
    system_prompt varchar(4096),
    tool_ids      text,
    tool_names    text,
    user_id       varchar(255)
);

CREATE TABLE IF NOT EXISTS ai_conversations (
    id         varchar(64) PRIMARY KEY,
    created_at timestamp(6) without time zone,
    title      varchar(255),
    updated_at timestamp(6) without time zone,
    user_id    varchar(255)
);

CREATE TABLE IF NOT EXISTS ai_mcp_connections (
    connection_id           varchar(255) PRIMARY KEY,
    args                    text,
    base_url                varchar(2048),
    command                 varchar(255),
    enabled                 boolean NOT NULL,
    env_vars                text,
    headers                 text,
    name                    varchar(255) NOT NULL,
    request_timeout_seconds integer,
    sse_endpoint            varchar(2048),
    transport_type          varchar(16) NOT NULL,
    user_id                 varchar(255) NOT NULL,
    CONSTRAINT ai_mcp_connections_transport_type_check
        CHECK (transport_type IN ('STDIO', 'SSE'))
);

CREATE TABLE IF NOT EXISTS sdui_artifact (
    artifact_id varchar(64) PRIMARY KEY,
    blob        bytea,
    created_at  timestamp(6) without time zone,
    device_id   varchar(64) NOT NULL,
    metadata    text NOT NULL,
    mime_type   varchar(128) NOT NULL,
    type        varchar(64) NOT NULL,
    user_id     varchar(255)
);

CREATE INDEX IF NOT EXISTS idx_sdui_artifact_device_type_created
    ON sdui_artifact (device_id, type, created_at);

CREATE TABLE IF NOT EXISTS sdui_business_definition (
    id         varchar(64) PRIMARY KEY,
    created_at timestamp(6) without time zone,
    definition text NOT NULL,
    name       varchar(128) NOT NULL,
    source     varchar(32) NOT NULL,
    status     varchar(24) NOT NULL,
    updated_at timestamp(6) without time zone,
    user_id    varchar(255) NOT NULL,
    version    integer NOT NULL
);

CREATE TABLE IF NOT EXISTS sdui_business_deployment (
    id              varchar(64) PRIMARY KEY,
    business_id     varchar(64) NOT NULL,
    deployed_at     timestamp(6) without time zone,
    device_statuses text NOT NULL,
    frozen_plans    text NOT NULL,
    slot_bindings   text NOT NULL,
    business_snapshot text NOT NULL DEFAULT '{}',
    status          varchar(24) NOT NULL,
    stopped_at      timestamp(6) without time zone,
    user_id         varchar(255) NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_biz_deploy_business
    ON sdui_business_deployment (business_id, status);

CREATE TABLE IF NOT EXISTS sdui_business_primary_view (
    device_id  varchar(64) PRIMARY KEY,
    scene_id   varchar(64),
    section    text NOT NULL,
    updated_at timestamp(6) without time zone,
    user_id    varchar(64)
);

CREATE TABLE IF NOT EXISTS sdui_business_run (
    id                varchar(64) PRIMARY KEY,
    business_id       varchar(64) NOT NULL,
    completed_at      timestamp(6) without time zone,
    deployment_id     varchar(64),
    device_id         varchar(64) NOT NULL,
    error             text,
    flow_key          varchar(64),
    invocation_id     varchar(64),
    started_at        timestamp(6) without time zone,
    status            varchar(24) NOT NULL,
    step_summaries    text NOT NULL,
    stopped_at_action varchar(128),
    stopped_at_index  integer,
    trigger_source    varchar(128),
    user_id           varchar(255) NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_biz_run_device
    ON sdui_business_run (device_id, started_at);
CREATE INDEX IF NOT EXISTS idx_biz_run_deployment
    ON sdui_business_run (deployment_id);

CREATE TABLE IF NOT EXISTS sdui_capability_snapshot (
    kind       varchar(16) NOT NULL,
    hash       varchar(80) NOT NULL,
    captured_at timestamp(6) without time zone,
    raw_schema bytea NOT NULL,
    PRIMARY KEY (kind, hash)
);

CREATE TABLE IF NOT EXISTS sdui_device (
    device_id                  varchar(64) PRIMARY KEY,
    claim_code                 varchar(12),
    claim_code_expire_at       timestamp(6) without time zone,
    claimed_at                 timestamp(6) without time zone,
    created_at                 timestamp(6) without time zone,
    last_seen_at               timestamp(6) without time zone,
    name                       varchar(100) NOT NULL,
    registration_status        varchar(24) NOT NULL,
    status                     varchar(16) NOT NULL,
    updated_at                 timestamp(6) without time zone,
    connected_at               timestamp(6) without time zone,
    connection_count           integer,
    session_id                 varchar(128),
    total_uptimes               bigint,
    notes                      varchar(500),
    user_id                    varchar(255),
    capabilities_reported_at   timestamp(6) without time zone,
    capabilities_schema_version varchar(64)
);

CREATE TABLE IF NOT EXISTS sdui_device_connection_log (
    id                bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    created_at        timestamp(6) without time zone,
    device_id         varchar(64) NOT NULL,
    disconnect_reason varchar(64),
    event_at          timestamp(6) without time zone NOT NULL,
    event_type        varchar(16) NOT NULL,
    ip_address        varchar(45),
    session_id        varchar(128),
    user_id           varchar(255)
);

CREATE TABLE IF NOT EXISTS sdui_device_telemetry (
    id                   bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
    created_at           timestamp(6) without time zone,
    device_id            varchar(64) NOT NULL,
    free_heap_internal   integer,
    free_heap_total      integer,
    temperature          double precision,
    uptimes              integer,
    wifi_rssi            integer,
    battery_mv           integer,
    battery_pct          integer,
    charging             boolean,
    ext_power_ctrl       boolean,
    ext_power_on         boolean,
    ext_power_present    boolean,
    frag_dma_pct         integer,
    frag_internal_pct    integer,
    frag_psram_pct       integer,
    free_heap_dma        integer,
    free_heap_psram      integer,
    ip                   varchar(255),
    largest_heap_dma     integer,
    largest_heap_internal integer,
    largest_heap_psram   integer,
    power_supported      boolean,
    user_id              varchar(255)
);

CREATE TABLE IF NOT EXISTS sdui_interaction_token (
    token         varchar(64) PRIMARY KEY,
    deployment_id varchar(64),
    device_id     varchar(64) NOT NULL,
    domain        varchar(16) NOT NULL,
    flow_key      varchar(64),
    issued_at     timestamp(6) without time zone,
    revoked_at    timestamp(6) without time zone,
    trigger_id    varchar(128)
);

CREATE INDEX IF NOT EXISTS idx_token_device
    ON sdui_interaction_token (device_id);
CREATE INDEX IF NOT EXISTS idx_token_deployment
    ON sdui_interaction_token (deployment_id);

CREATE TABLE IF NOT EXISTS sdui_screen_ownership (
    device_id       varchar(64) PRIMARY KEY,
    user_id         varchar(64),
    business_id     varchar(128) NOT NULL,
    deployment_id   varchar(64) NOT NULL,
    flow_key        varchar(128) NOT NULL,
    trigger_source  varchar(128),
    triggered_at    timestamp(6) without time zone NOT NULL
);

-- Spring AI JDBC chat memory schema (Spring AI 1.0.3 PostgreSQL contract).
CREATE TABLE IF NOT EXISTS spring_ai_chat_memory (
    conversation_id varchar(36) NOT NULL,
    content          text NOT NULL,
    type             varchar(10) NOT NULL
        CHECK (type IN ('USER', 'ASSISTANT', 'SYSTEM', 'TOOL')),
    "timestamp"     timestamp without time zone NOT NULL
);

CREATE INDEX IF NOT EXISTS spring_ai_chat_memory_conversation_id_timestamp_idx
    ON spring_ai_chat_memory (conversation_id, "timestamp");

-- Spring AI PgVectorStore contract, configured for 1024-dimensional embeddings.
CREATE TABLE IF NOT EXISTS document_chunks (
    id        uuid PRIMARY KEY,
    content   text,
    metadata  json,
    embedding vector(1024)
);

CREATE INDEX IF NOT EXISTS document_chunks_embedding_hnsw_idx
    ON document_chunks USING hnsw (embedding vector_cosine_ops);
