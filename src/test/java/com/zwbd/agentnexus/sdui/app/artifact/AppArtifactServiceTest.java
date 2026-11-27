package com.zwbd.agentnexus.sdui.app.artifact;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AppArtifactServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private AppArtifactStore store;
    private AppArtifactFiles files;
    private AppArtifactService service;
    private static final String HASH = "a".repeat(64);

    @BeforeEach
    void setUp() {
        store = mock(AppArtifactStore.class);
        files = mock(AppArtifactFiles.class);
        service = new AppArtifactService(store, files);
    }

    @Test
    void registerDedupsByHash() {
        when(store.findByHash("owner", HASH)).thenReturn(Optional.of(artifact("art-1")));
        Map<String, Object> result = service.register("owner", "audio", "audio/pcm_s16le", 1000, HASH);
        assertEquals("art-1", result.get("artifactId"));
        assertEquals(true, result.get("reused"));
        verify(store, never()).insert(any(), any(), any(), anyLong(), any(), any());
    }

    @Test
    void registerInsertsWhenNew() {
        when(store.findByHash("owner", HASH)).thenReturn(Optional.empty());
        when(store.insert(eq("owner"), eq("audio"), eq("audio/pcm_s16le"), eq(1000L), eq(HASH), any()))
                .thenReturn(artifact("art-2"));
        Map<String, Object> result = service.register("owner", "audio", "audio/pcm_s16le", 1000, HASH);
        assertEquals("art-2", result.get("artifactId"));
        assertEquals(false, result.get("reused"));
        verify(store).insert(eq("owner"), eq("audio"), eq("audio/pcm_s16le"), eq(1000L), eq(HASH), any());
    }

    @Test
    void registerRejectsBadIdentity() {
        var failure = assertThrows(OperationFailure.class, () -> service.register("owner", "audio", "audio/pcm", 10, "not-hex"));
        assertEquals("invalid_artifact", failure.code);
    }

    @Test
    void typedReferenceValidatesKindAndReadiness() {
        when(store.get("owner", "art-1")).thenReturn(artifact("art-1"));
        var value = mapper.createObjectNode().put("artifactId", "art-1").put("type", "audio");
        service.requireTypedReference("owner", value, "audio");
        verify(store).get("owner", "art-1");
    }

    @Test
    void typedReferenceRejectsWrongKind() {
        when(store.get("owner", "art-1")).thenReturn(new AppArtifactStore.Artifact("art-1", "image", "image/png", 10, HASH, "ready", Instant.now().plusSeconds(60)));
        var value = mapper.createObjectNode().put("artifactId", "art-1").put("type", "audio");
        var failure = assertThrows(OperationFailure.class, () -> service.requireTypedReference("owner", value, "audio"));
        assertEquals("artifact_not_ready", failure.code);
    }

    @Test
    void retainAndReleaseDelegate() {
        when(store.get("owner", "art-1")).thenReturn(artifact("art-1"));
        when(store.retain("owner", "art-1", "run:r1")).thenReturn("ref-1");
        assertEquals("ref-1", service.retain("owner", "art-1", "run:r1").get("referenceId"));
        service.release("owner", "ref-1");
        verify(store).release("owner", "ref-1");
    }

    @Test
    void uploadStoresBytesAndRegistersMetadata() {
        byte[] bytes = "hello".getBytes();
        when(store.findByHash(eq("owner"), anyString())).thenReturn(Optional.empty());
        when(store.insert(eq("owner"), eq("audio"), eq("audio/pcm_s16le"), eq((long) bytes.length), anyString(), any()))
                .thenReturn(artifact("art-2"));
        Map<String, Object> result = service.upload("owner", "audio", "audio/pcm_s16le", bytes);
        assertEquals("art-2", result.get("artifactId"));
        verify(files).write(anyString(), eq(bytes));
        verify(store).insert(eq("owner"), eq("audio"), eq("audio/pcm_s16le"), eq((long) bytes.length), anyString(), any());
    }

    @Test
    void contentReadsOwnedBytes() {
        when(store.get("owner", "art-1")).thenReturn(artifact("art-1"));
        when(files.read(HASH)).thenReturn(new byte[]{1, 2, 3});
        assertArrayEquals(new byte[]{1, 2, 3}, service.content("owner", "art-1"));
    }

    private AppArtifactStore.Artifact artifact(String id) {
        return new AppArtifactStore.Artifact(id, "audio", "audio/pcm_s16le", 1000, HASH, "ready", Instant.now().plusSeconds(60));
    }
}
