CREATE TABLE agent_presentation_operation (
    id varchar(64) PRIMARY KEY,
    owner_id varchar(128) NOT NULL,
    request_id varchar(128),
    operation_name varchar(128) NOT NULL,
    arguments jsonb NOT NULL,
    result jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    finished_at timestamptz,
    UNIQUE (owner_id, request_id)
);
CREATE INDEX agent_presentation_operation_retention ON agent_presentation_operation (created_at);
