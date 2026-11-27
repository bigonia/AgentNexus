-- V18 has already been applied. Strengthen ownership in a separate migration
-- before V19 creates assignments referencing this composite key.
ALTER TABLE sdui_resource_version
    ADD CONSTRAINT uq_sdui_resource_version_owner UNIQUE (user_id, resource_id, id);

ALTER TABLE sdui_resource
    DROP CONSTRAINT fk_sdui_resource_current_version;

ALTER TABLE sdui_resource
    ADD CONSTRAINT fk_sdui_resource_current_version FOREIGN KEY (user_id, id, current_version_id)
        REFERENCES sdui_resource_version (user_id, resource_id, id) DEFERRABLE INITIALLY DEFERRED;
