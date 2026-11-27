package com.zwbd.agentnexus.sdui.artifact.persistence;

import com.zwbd.agentnexus.sdui.artifact.contract.ArtifactStore;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JpaArtifactStoreTest {

    @Test
    void persistsArtifactAndReturnsDomainProjection() {
        SduiArtifactRepository repository = mock(SduiArtifactRepository.class);
        when(repository.save(any())).thenAnswer(invocation -> {
            SduiArtifactEntity entity = invocation.getArgument(0);
            entity.setCreatedAt(java.time.LocalDateTime.parse("2026-09-25T12:00:00"));
            return entity;
        });
        JpaArtifactStore store = new JpaArtifactStore(repository);
        byte[] payload = {4, 5, 6};

        ArtifactStore.StoredArtifact saved = store.save("dev-1", "audio/recording", "audio/wav",
                Map.of("durationMs", 100), payload);

        assertEquals("dev-1", saved.deviceId());
        assertEquals("audio/recording", saved.type());
        assertEquals(3, saved.blobBytes());
        assertArrayEquals(payload, saved.blob());
        verify(repository).save(any(SduiArtifactEntity.class));
    }

    @Test
    void readsMetadataAndLatestThroughDomainProjection() {
        SduiArtifactRepository repository = mock(SduiArtifactRepository.class);
        SduiArtifactEntity entity = new SduiArtifactEntity();
        entity.setArtifactId("art-1");
        entity.setDeviceId("dev-1");
        entity.setType("audio/recording");
        entity.setMimeType("audio/wav");
        entity.setMetadata(Map.of("text", "hello"));
        when(repository.findById("art-1")).thenReturn(Optional.of(entity));
        when(repository.findFirstByDeviceIdAndTypeOrderByCreatedAtDesc("dev-1", "audio/recording"))
                .thenReturn(Optional.of(entity));
        JpaArtifactStore store = new JpaArtifactStore(repository);

        assertEquals("hello", store.find("art-1").orElseThrow().metadata().get("text"));
        assertEquals("art-1", store.findLatest("dev-1", "audio/recording").orElseThrow().artifactId());
    }
}
