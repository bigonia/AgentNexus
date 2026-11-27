package com.zwbd.agentnexus.sdui.artifact;

import com.zwbd.agentnexus.sdui.artifact.contract.ArtifactStore;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SduiArtifactServiceTest {

    @Test
    void storesAndProjectsArtifactWithoutExposingPersistenceEntity() {
        ArtifactStore store = mock(ArtifactStore.class);
        byte[] payload = {1, 2, 3};
        when(store.save("dev-1", SduiArtifactService.AUDIO_RECORDING, "audio/wav",
                Map.of("text", "hello", "durationMs", 100), payload))
                .thenReturn(artifact(payload));
        SduiArtifactService service = new SduiArtifactService(store);

        ArtifactView mapped = service.save("dev-1", SduiArtifactService.AUDIO_RECORDING, "audio/wav",
                Map.of("text", "hello", "durationMs", 100), payload);

        assertEquals("dev-1", mapped.deviceId());
        assertEquals("artifact:art-1", mapped.artifactRef());
        assertEquals("/api/v1/sdui/artifacts/art-1/blob", mapped.blobUrl());
        assertEquals("hello", mapped.text());
        assertEquals(3, mapped.blobBytes());
        verify(store).save("dev-1", SduiArtifactService.AUDIO_RECORDING, "audio/wav",
                Map.of("text", "hello", "durationMs", 100), payload);
    }

    @Test
    void returnsDefensiveBlobPayload() {
        ArtifactStore store = mock(ArtifactStore.class);
        when(store.find("art-1")).thenReturn(Optional.of(artifact(new byte[]{1, 2, 3})));
        SduiArtifactService service = new SduiArtifactService(store);

        var blob = service.findBlob("art-1").orElseThrow();
        byte[] first = blob.content();
        byte[] second = blob.content();

        assertNotSame(first, second);
        assertEquals(3, second.length);
    }

    @Test
    void mapsLatestArtifactFromStoreProjection() {
        ArtifactStore store = mock(ArtifactStore.class);
        when(store.findLatest("dev-1", SduiArtifactService.AUDIO_RECORDING))
                .thenReturn(Optional.of(artifact(null)));
        SduiArtifactService service = new SduiArtifactService(store);

        ArtifactView view = service.findLatestView("dev-1", SduiArtifactService.AUDIO_RECORDING).orElseThrow();

        assertEquals("art-1", view.artifactId());
        assertEquals("audio/wav", view.mimeType());
    }

    private ArtifactStore.StoredArtifact artifact(byte[] payload) {
        return new ArtifactStore.StoredArtifact("art-1", "dev-1", SduiArtifactService.AUDIO_RECORDING,
                "audio/wav", Map.of("text", "hello", "durationMs", 100),
                payload == null ? 0 : payload.length, "2026-06-23T09:00:00", payload);
    }
}
