CREATE TABLE sdui_local_recording (
 user_id varchar(255) NOT NULL REFERENCES platform_user(id), device_id varchar(255) NOT NULL,
 recording_id varchar(36) NOT NULL, revision bigint NOT NULL DEFAULT 0,
 snapshot jsonb NOT NULL DEFAULT '{}', download_state varchar(32) NOT NULL DEFAULT 'idle',
 download_error varchar(128), file_id varchar(36) NOT NULL, updated_at timestamptz NOT NULL DEFAULT now(),
 PRIMARY KEY(user_id,device_id,recording_id)
);
CREATE TABLE sdui_local_segment (
 user_id varchar(255) NOT NULL, device_id varchar(255) NOT NULL, recording_id varchar(36) NOT NULL,
 segment_index int NOT NULL, sha256 varchar(64) NOT NULL, size bigint NOT NULL,
 sample_offset bigint NOT NULL, sample_count bigint NOT NULL,
 durable_offset bigint NOT NULL DEFAULT 0, verified boolean NOT NULL DEFAULT false,
 PRIMARY KEY(user_id,device_id,recording_id,segment_index),
 FOREIGN KEY(user_id,device_id,recording_id) REFERENCES sdui_local_recording ON DELETE CASCADE
);
CREATE TABLE sdui_local_device_lease (
 device_id varchar(255) PRIMARY KEY, owner varchar(36) NOT NULL, expires_at timestamptz NOT NULL
);
CREATE TABLE sdui_rgb_sync_effect (
 user_id varchar(255) NOT NULL REFERENCES platform_user(id), device_id varchar(255) NOT NULL,
 effect_id varchar(36) NOT NULL, revision bigint NOT NULL, desired jsonb NOT NULL,
 stopped boolean NOT NULL DEFAULT false, observation jsonb,
 updated_at timestamptz NOT NULL DEFAULT now(), PRIMARY KEY(user_id,device_id)
);
CREATE INDEX idx_local_recording_jobs ON sdui_local_recording(download_state,updated_at);

-- Unknown terminal records after a device changes owners are quarantined.
CREATE TABLE sdui_local_device_owner (
 device_id varchar(255) PRIMARY KEY, first_user_id varchar(255) NOT NULL REFERENCES platform_user(id)
);

CREATE INDEX idx_local_recording_identity ON sdui_local_recording(device_id,recording_id);
