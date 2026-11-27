CREATE TABLE sdui_interaction_entry (
    user_id varchar(128) NOT NULL,
    workflow_id varchar(128) NOT NULL,
    device_id varchar(128) NOT NULL,
    revision integer NOT NULL,
    definition jsonb NOT NULL,
    target_device_id varchar(128),
    PRIMARY KEY (user_id, workflow_id, device_id)
);

CREATE TABLE sdui_interaction_request (
    id varchar(64) PRIMARY KEY,
    user_id varchar(128) NOT NULL,
    request_id varchar(128) NOT NULL,
    request jsonb NOT NULL,
    result jsonb NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (user_id, request_id)
);
