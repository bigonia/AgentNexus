package com.zwbd.agentnexus.sdui.v2.audio;

import com.zwbd.agentnexus.sdui.artifact.contract.ArtifactStore;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import com.zwbd.agentnexus.sdui.v2.transport.sink.AudioUplinkBinarySink;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class UplinkAudioCaptureTest {

    @Test
    void localContextOwnsCaptureWhileTimedExpectationKeepsItsSessionIdentity() {
        ArtifactStore artifacts = mock(ArtifactStore.class);
        when(artifacts.save(any(), any(), any(), any(), any()))
                .thenReturn(new ArtifactStore.StoredArtifact("audio", "dev-1", "audio/recording",
                        "audio/L16", Map.of(), 4, null, new byte[]{1, 2, 3, 4}));
        DeviceTenantScope tenant = mock(DeviceTenantScope.class);
        org.mockito.Mockito.doAnswer(invocation -> { invocation.<Runnable>getArgument(1).run(); return null; })
                .when(tenant).runWith(org.mockito.ArgumentMatchers.anyString(), any());
        UplinkAudioCapture capture = new UplinkAudioCapture(artifacts, tenant);
        capture.onStreamStarted("dev-1", "business");
        capture.onAudioChunk("dev-1", new byte[]{1, 2, 3, 4});
        capture.onStreamEnded("dev-1", "stopped");
        assertTrue(capture.takeCompleted("dev-1", "business").isPresent());
        capture.expectCapture("dev-1", "timed-session");
        capture.onStreamStarted("dev-1", "business");
        capture.onAudioChunk("dev-1", new byte[]{1, 2, 3, 4});
        capture.onStreamEnded("dev-1", "stopped");
        assertTrue(capture.takeCompleted("dev-1", "timed-session").isPresent());
        assertTrue(capture.takeCompleted("dev-1", "business").isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"connection_taken_over", "connection_lost"})
    void interruptedConnectionArchivesPartialRecordingOnceAndAllowsANewCapture(String reason) {
        ArtifactStore artifacts = mock(ArtifactStore.class);
        when(artifacts.save(any(), any(), any(), any(), any()))
                .thenReturn(new ArtifactStore.StoredArtifact("partial-audio", "dev-1", "audio/recording",
                        "audio/L16", Map.of(), 4, null, new byte[]{1, 2, 3, 4}));
        DeviceTenantScope deviceTenant = mock(DeviceTenantScope.class);
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(deviceTenant).runWith(org.mockito.ArgumentMatchers.anyString(), any());
        UplinkAudioCapture capture = new UplinkAudioCapture(artifacts, deviceTenant);
        AudioStreamService streams = new AudioStreamService(new V2ProtocolProperties(), List.of(capture));
        AudioUplinkBinarySink sink = new AudioUplinkBinarySink(streams, capture);
        AudioConnectionLifecycleListener listener = new AudioConnectionLifecycleListener(streams);

        streams.start("dev-1", AudioStreamService.Direction.UPLINK);
        capture.onStreamStarted("dev-1");
        assertTrue(sink.onData(new V2Contexts.BinaryContext("dev-1", 1, new byte[]{1, 2, 3, 4})));
        if (reason.equals("connection_taken_over")) {
            listener.onConnectionTakenOver(new DeviceConnectionTakenOverEvent("dev-1", 1, 2));
        } else {
            listener.onDisconnected(new DeviceDisconnectedEvent("dev-1"));
        }
        // A later disconnect/stop must not discard or archive the completed partial recording again.
        listener.onDisconnected(new DeviceDisconnectedEvent("dev-1"));
        assertFalse(streams.stop("dev-1").ok());
        assertFalse(sink.onData(new V2Contexts.BinaryContext("dev-1", 2, new byte[]{5, 6})));
        var state = streams.stateOf("dev-1").orElseThrow();
        assertEquals(AudioStreamService.State.ABNORMAL, state.state());
        assertEquals(reason, state.endReason());
        assertEquals(4, state.bytesReceived());
        var partial = capture.takeCompleted("dev-1").orElseThrow();
        assertEquals(reason, partial.endReason());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, partial.payload().pcm());
        org.mockito.Mockito.verify(artifacts).save(any(), any(), any(), any(), any());
        assertFalse(capture.takeCompleted("dev-1").isPresent());

        assertTrue(streams.start("dev-1", AudioStreamService.Direction.UPLINK).ok());
        capture.onStreamStarted("dev-1");
        assertTrue(sink.onData(new V2Contexts.BinaryContext("dev-1", 2, new byte[]{7, 8})));
        assertEquals(2, streams.stateOf("dev-1").orElseThrow().bytesReceived());
    }

    @Test
    void uplinkLimitAbortsStreamAndArchivesOnlyTheAcceptedPartialAudio() {
        ArtifactStore artifacts = mock(ArtifactStore.class);
        when(artifacts.save(any(), any(), any(), any(), any()))
                .thenReturn(new ArtifactStore.StoredArtifact("partial-audio", "dev-1", "audio/recording",
                        "audio/L16", Map.of(), 3, null, new byte[]{1, 2, 3}));
        DeviceTenantScope deviceTenant = mock(DeviceTenantScope.class);
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(deviceTenant).runWith(org.mockito.ArgumentMatchers.anyString(), any());
        UplinkAudioCapture capture = new UplinkAudioCapture(artifacts, deviceTenant);
        V2ProtocolProperties properties = new V2ProtocolProperties();
        properties.setMaxUplinkAudioBytes(4);
        AudioStreamService streams = new AudioStreamService(properties, List.of(capture));
        AudioUplinkBinarySink sink = new AudioUplinkBinarySink(streams, capture);

        assertTrue(streams.start("dev-1", AudioStreamService.Direction.UPLINK).ok());
        capture.onStreamStarted("dev-1");
        assertTrue(sink.onData(new V2Contexts.BinaryContext("dev-1", 1, new byte[]{1, 2, 3})));
        assertFalse(sink.onData(new V2Contexts.BinaryContext("dev-1", 1, new byte[]{4, 5})));

        var state = streams.stateOf("dev-1").orElseThrow();
        assertEquals(AudioStreamService.State.ABNORMAL, state.state());
        assertEquals(ProtocolErrors.REASON_BUFFER_FULL, state.endReason());
        assertEquals(3, state.bytesReceived());
        var partial = capture.takeCompleted("dev-1").orElseThrow();
        assertEquals("partial-audio", partial.artifactId());
        assertEquals(ProtocolErrors.REASON_BUFFER_FULL, partial.endReason());
        assertArrayEquals(new byte[]{1, 2, 3}, partial.payload().pcm());
        assertFalse(streams.onUplinkData("dev-1", new byte[]{6}), "data after overflow is not accepted");
    }

    @Test
    void startingANewCaptureDiscardsUnconsumedAudioFromThePreviousSession() {
        ArtifactStore artifacts = mock(ArtifactStore.class);
        when(artifacts.save(any(), any(), any(), any(), any()))
                .thenReturn(new ArtifactStore.StoredArtifact("old-audio", "dev-1", "audio/recording",
                        "audio/L16", Map.of(), 2, null, new byte[]{1, 2}));
        DeviceTenantScope deviceTenant = mock(DeviceTenantScope.class);
        org.mockito.Mockito.doAnswer(invocation -> {
            invocation.<Runnable>getArgument(1).run();
            return null;
        }).when(deviceTenant).runWith(org.mockito.ArgumentMatchers.anyString(), any());
        UplinkAudioCapture capture = new UplinkAudioCapture(artifacts, deviceTenant);

        capture.onStreamStarted("dev-1");
        capture.onAudioChunk("dev-1", new byte[]{1, 2});
        capture.onStreamEnded("dev-1", "stopped");

        capture.onStreamStarted("dev-1");
        assertFalse(capture.takeCompleted("dev-1").isPresent(),
                "a later recording session must not inherit an older unconsumed artifact");
        capture.onStreamEnded("dev-1", "stopped");
    }

    @Test
    void completedUplinkIsArchivedAndCanOnlyBeConsumedOnce() {
        ArtifactStore artifacts = mock(ArtifactStore.class);
        when(artifacts.save(any(), any(), any(), any(), any()))
                .thenReturn(new ArtifactStore.StoredArtifact("audio-1", "dev-1", "audio/recording",
                        "audio/L16", Map.of(), 2, null, new byte[]{1, 2}));
        DeviceTenantScope deviceTenant = mock(DeviceTenantScope.class);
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
