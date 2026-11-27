package com.zwbd.agentnexus.sdui.artifact.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface SduiArtifactRepository extends JpaRepository<SduiArtifactEntity, String> {
    Optional<SduiArtifactEntity> findFirstByDeviceIdAndTypeOrderByCreatedAtDesc(String deviceId, String type);

    Optional<SduiArtifactEntity> findFirstByDeviceIdAndTypeAndCaptureSessionIdOrderByCreatedAtDesc(
            String deviceId, String type, String captureSessionId);
}
