package com.zwbd.agentnexus.sdui.artifact.contract;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/** Persistence boundary for artifact metadata and payloads. */
public interface ArtifactStore {
    StoredArtifact save(String deviceId, String type, String mimeType,
                        Map<String, Object> metadata, byte[] blob);

    Optional<StoredArtifact> find(String artifactId);

    Optional<StoredArtifact> findLatest(String deviceId, String type);

    /** Recover a persisted recording by the capture-session identity assigned by orchestration. */
    default Optional<StoredArtifact> findByCaptureSessionId(String deviceId, String captureSessionId) {
        return Optional.empty();
    }

    void delete(String artifactId);

    record StoredArtifact(String artifactId, String deviceId, String type, String mimeType,
                          Map<String, Object> metadata, int blobBytes, String createdAt,
                          byte[] blob) {
        public StoredArtifact {
            metadata = metadata == null ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
            blob = blob == null ? null : blob.clone();
        }

        @Override
        public byte[] blob() {
            return blob == null ? null : blob.clone();
        }
    }
}
