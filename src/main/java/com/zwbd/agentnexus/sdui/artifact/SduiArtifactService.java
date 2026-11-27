package com.zwbd.agentnexus.sdui.artifact;

import com.zwbd.agentnexus.sdui.artifact.contract.ArtifactStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.ZoneId;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

@Service
@Slf4j
public class SduiArtifactService {

    public static final String AUDIO_RECORDING = "audio/recording";
    public static final String AUDIO_RECORD_LATEST = "audio-record-latest";

    private final ArtifactStore store;

    public SduiArtifactService(ArtifactStore store) {
        this.store = store;
    }

    public ArtifactView save(String deviceId, String type, String mimeType,
                             Map<String, Object> metadata, byte[] blob) {
        ArtifactStore.StoredArtifact artifact = store.save(deviceId, type, mimeType, metadata, blob);
        log.info("SDUI artifact stored: artifactId={}, device={}, type={}, mimeType={}, blobBytes={}",
                artifact.artifactId(), deviceId, type, mimeType, artifact.blobBytes());
        return toView(artifact);
    }

    public Optional<ArtifactView> findView(String artifactId) {
        return store.find(artifactId).map(this::toView);
    }

    public Optional<ArtifactBlob> findBlob(String artifactId) {
        return store.find(artifactId)
                .filter(artifact -> artifact.blob() != null)
                .map(artifact -> new ArtifactBlob(artifact.mimeType(), artifact.artifactId(), artifact.blob()));
    }

    public Optional<ArtifactView> findLatestView(String deviceId, String type) {
        return store.findLatest(deviceId, type).map(this::toView);
    }

    private ArtifactView toView(ArtifactStore.StoredArtifact artifact) {
        Map<String, Object> metadata = artifact.metadata() == null
                ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(artifact.metadata()));
        String createdAtIso = artifact.createdAt() == null ? null
                : java.time.LocalDateTime.parse(artifact.createdAt()).atZone(ZoneId.systemDefault())
                    .toInstant().toString();
        return new ArtifactView(artifact.artifactId(), "artifact:" + artifact.artifactId(),
                "/api/v1/sdui/artifacts/" + artifact.artifactId() + "/blob", artifact.deviceId(), artifact.type(),
                artifact.mimeType(), metadata,
                string(metadata.getOrDefault("text", metadata.getOrDefault("sttText", ""))),
                metadata.get("durationMs"), metadata.get("sampleRate"), artifact.blobBytes(),
                artifact.createdAt(), createdAtIso);
    }

    private String string(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    public record ArtifactBlob(String mimeType, String fileName, byte[] content) {
        public ArtifactBlob {
            content = content.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }
}
