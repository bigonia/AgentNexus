package com.zwbd.agentnexus.sdui.orchestration.contract;

import java.util.Map;
import java.util.Optional;

/** Persistence port for the last complete device view and the rule group active with it. */
public interface PrimaryViewSnapshotPort {

    record Snapshot(Map<String, Object> section, String sceneId) {
    }

    Optional<Snapshot> find(String deviceId);

    void save(String deviceId, Map<String, Object> section, String sceneId);

    void delete(String deviceId);
}
