ALTER TABLE sdui_agent_token ADD COLUMN deployment boolean NOT NULL DEFAULT false;

CREATE TABLE sdui_agent_deployment_request (
    user_id varchar(255) NOT NULL,
    request_id varchar(128) NOT NULL,
    request_fingerprint text NOT NULL,
    deployment_id varchar(64) NOT NULL,
    created_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (user_id, request_id)
);
