-- Authoring foundation only. No conversion, deletion, or changes to existing installations.
CREATE TABLE sdui_app (
    id varchar(128) PRIMARY KEY,
    user_id varchar(255) NOT NULL REFERENCES platform_user(id),
    revision integer NOT NULL DEFAULT 1 CHECK (revision > 0),
    definition jsonb NOT NULL CHECK (jsonb_typeof(definition) = 'object'),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (id, user_id)
);
CREATE INDEX idx_sdui_app_owner_updated ON sdui_app(user_id, updated_at DESC, id);

CREATE TABLE sdui_app_revision (
    app_id varchar(128) NOT NULL,
    user_id varchar(255) NOT NULL,
    revision integer NOT NULL CHECK (revision > 0),
    definition jsonb NOT NULL CHECK (jsonb_typeof(definition) = 'object'),
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (app_id, revision),
    FOREIGN KEY (app_id, user_id) REFERENCES sdui_app(id, user_id)
);
