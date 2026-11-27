CREATE TABLE sdui_agent_token (
    id varchar(64) PRIMARY KEY,
    user_id varchar(255) NOT NULL,
    token_hash varchar(64) NOT NULL UNIQUE,
    created_at timestamp with time zone NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_agent_token_user ON sdui_agent_token(user_id);
