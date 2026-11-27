ALTER TABLE sdui_resource
    ADD COLUMN sha256 varchar(64),
    ADD COLUMN size bigint,
    ADD COLUMN storage_key varchar(160),
    ADD COLUMN technical_metadata jsonb;

DO $$
BEGIN
    IF EXISTS (
        SELECT 1
        FROM sdui_resource r
        LEFT JOIN sdui_resource_version v
          ON v.user_id = r.user_id AND v.resource_id = r.id
        WHERE v.id IS NULL
    ) THEN
        RAISE EXCEPTION 'Cannot simplify SD resources: catalog rows without stored content need manual recovery';
    END IF;
END $$;

CREATE TEMPORARY TABLE sdui_resource_flat ON COMMIT DROP AS
WITH ranked AS (
    SELECT r.user_id,
           r.id AS old_resource_id,
           v.id AS old_version_id,
           v.sha256,
           v.size,
           v.storage_key,
           v.technical_metadata,
           r.type,
           r.title,
           r.artist,
           r.tags,
           r.created_at,
           row_number() OVER (
               PARTITION BY r.user_id, v.sha256
               ORDER BY (v.id = r.current_version_id) DESC,
                        r.created_at ASC, r.id ASC, v.created_at ASC, v.id ASC
           ) AS hash_rank
    FROM sdui_resource r
    JOIN sdui_resource_version v
      ON v.user_id = r.user_id AND v.resource_id = r.id
), canonical AS (
    SELECT user_id, sha256,
           CASE WHEN old_version_id = (
               SELECT current_version_id FROM sdui_resource WHERE user_id = ranked.user_id AND id = ranked.old_resource_id
           ) THEN old_resource_id ELSE old_version_id END AS resource_id,
           size, storage_key, technical_metadata, type, title, artist, tags, created_at
    FROM ranked WHERE hash_rank = 1
)
SELECT * FROM canonical;

CREATE TEMPORARY TABLE sdui_resource_version_map ON COMMIT DROP AS
SELECT v.user_id, v.id AS version_id, f.resource_id, v.sha256
FROM sdui_resource_version v
JOIN sdui_resource_flat f ON f.user_id = v.user_id AND f.sha256 = v.sha256;

UPDATE sdui_resource_sync_job j
SET params = jsonb_set(
        (j.params - 'versionId'),
        '{resourceId}',
        to_jsonb(m.resource_id),
        true
    )
FROM sdui_resource_version_map m
WHERE j.user_id = m.user_id
  AND j.params ? 'versionId'
  AND j.params->>'versionId' = m.version_id;

DROP TABLE sdui_device_resource_assignment;
ALTER TABLE sdui_resource DROP CONSTRAINT fk_sdui_resource_current_version;
DROP TABLE sdui_resource_version;

DELETE FROM sdui_resource;

INSERT INTO sdui_resource (
    id, user_id, type, title, artist, tags, sha256, size, storage_key, technical_metadata,
    created_at, updated_at, row_version
)
SELECT resource_id, user_id, type, title, artist, tags, sha256, size, storage_key, technical_metadata,
       created_at, created_at, 0
FROM sdui_resource_flat;

ALTER TABLE sdui_resource
    DROP COLUMN current_version_id,
    DROP COLUMN cover_resource_id,
    DROP COLUMN metadata_revision,
    DROP COLUMN archived,
    ALTER COLUMN sha256 SET NOT NULL,
    ALTER COLUMN size SET NOT NULL,
    ALTER COLUMN storage_key SET NOT NULL,
    ALTER COLUMN technical_metadata SET NOT NULL,
    ADD CONSTRAINT ck_sdui_resource_sha256 CHECK (sha256 ~ '^[0-9a-f]{64}$'),
    ADD CONSTRAINT ck_sdui_resource_size CHECK (size BETWEEN 64 AND 8388608),
    ADD CONSTRAINT uq_sdui_resource_user_sha256 UNIQUE (user_id, sha256);

DROP INDEX IF EXISTS idx_sdui_resource_active_updated;
CREATE INDEX idx_sdui_resource_user_updated ON sdui_resource (user_id, updated_at DESC);

