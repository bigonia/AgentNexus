package com.zwbd.agentnexus.sdui.artifact.persistence;

import com.zwbd.agentnexus.sdui.artifact.contract.ArtifactStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class JpaArtifactStore implements ArtifactStore {

    private final SduiArtifactRepository repository;

    @Override
    @Transactional
    public StoredArtifact save(String deviceId, String type, String mimeType,
                               Map<String, Object> metadata, byte[] blob) {
        SduiArtifactEntity entity = new SduiArtifactEntity();
        entity.setArtifactId(UUID.randomUUID().toString());
        entity.setDeviceId(deviceId);
        entity.setType(type);
        entity.setMimeType(mimeType);
        entity.setMetadata(metadata == null ? new LinkedHashMap<>() : new LinkedHashMap<>(metadata));
        Object captureSessionId = entity.getMetadata().get("captureSessionId");
        if (captureSessionId instanceof String sessionId) entity.setCaptureSessionId(sessionId);
        entity.setBlob(blob == null ? null : blob.clone());
        return toStored(repository.save(entity));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<StoredArtifact> find(String artifactId) {
        return repository.findById(artifactId).map(this::toStored);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<StoredArtifact> findLatest(String deviceId, String type) {
        return repository.findFirstByDeviceIdAndTypeOrderByCreatedAtDesc(deviceId, type).map(this::toStored);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<StoredArtifact> findByCaptureSessionId(String deviceId, String captureSessionId) {
        if (deviceId == null || captureSessionId == null || captureSessionId.isBlank()) return Optional.empty();
        return repository.findFirstByDeviceIdAndTypeAndCaptureSessionIdOrderByCreatedAtDesc(
                deviceId, "audio/recording", captureSessionId).map(this::toStored);
    }

    @Override
    @Transactional
    public void delete(String artifactId) {
        if (artifactId != null && !artifactId.isBlank()) repository.deleteById(artifactId);
    }

    private StoredArtifact toStored(SduiArtifactEntity entity) {
        byte[] blob = entity.getBlob();
        return new StoredArtifact(entity.getArtifactId(), entity.getDeviceId(), entity.getType(),
                entity.getMimeType(), entity.getMetadata(), blob == null ? 0 : blob.length,
                entity.getCreatedAt() == null ? null : entity.getCreatedAt().toString(), blob);
    }
}
