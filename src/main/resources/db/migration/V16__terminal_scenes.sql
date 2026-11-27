CREATE TABLE sdui_terminal_scene_config (
    device_id varchar(64) PRIMARY KEY,
    user_id varchar(64) NOT NULL,
    settings text NOT NULL,
    updated_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE TABLE sdui_agent_interaction (
    id varchar(36) PRIMARY KEY,
    device_id varchar(64) NOT NULL,
    user_id varchar(64) NOT NULL,
    client_id varchar(100) NOT NULL,
    state varchar(24) NOT NULL,
    selected_value varchar(100),
    created_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    expires_at timestamp NOT NULL,
    completed_at timestamp
);
CREATE INDEX idx_agent_interaction_expiry ON sdui_agent_interaction(state, expires_at);
CREATE INDEX idx_agent_interaction_owner ON sdui_agent_interaction(user_id, client_id, id);

CREATE TABLE sdui_agent_input (
    cursor bigserial PRIMARY KEY,
    device_id varchar(64) NOT NULL,
    user_id varchar(64) NOT NULL,
    client_id varchar(100) NOT NULL,
    trigger_id varchar(100) NOT NULL,
    created_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX idx_agent_input_client ON sdui_agent_input(user_id,client_id,device_id,cursor);
