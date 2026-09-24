package com.zwbd.agentnexus.sdui.v2.audio;

import com.zwbd.agentnexus.sdui.artifact.SduiArtifactEntity;
import com.zwbd.agentnexus.sdui.artifact.SduiArtifactService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceTenantContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UplinkAudioCaptureTest {

    @Test
    void completedUplinkIsArchivedAndCanOnlyBeConsumedOnce() {
        SduiArtifactService artifacts = mock(SduiArtifactService.class);
        SduiArtifactEntity saved = new SduiArtifactEntity();
        saved.setArtifactId("audio-1");
        when(artifacts.save(any(), any(), any(), any(), any())).thenReturn(saved);
        DeviceTenantContext deviceTenant = mock(DeviceTenantContext.class);
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(deviceTenant).runWith(org.mockito.ArgumentMatchers.anyString(), any());
        UplinkAudioCapture capture = new UplinkAudioCapture(artifacts, deviceTenant);

        capture.onStreamStarted("dev-1");
        capture.onAudioChunk("dev-1", new byte[]{1, 2});
        capture.onAudioChunk("dev-1", new byte[]{3, 4});
        capture.onStreamEnded("dev-1", "stopped");

        var completed = capture.takeCompleted("dev-1");
        assertTrue(completed.isPresent());
        assertEquals("audio-1", completed.get().artifactId());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, completed.get().payload().pcm());
        assertFalse(capture.takeCompleted("dev-1").isPresent());
    }
}
