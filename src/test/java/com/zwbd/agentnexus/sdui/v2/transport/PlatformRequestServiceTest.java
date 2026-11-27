package com.zwbd.agentnexus.sdui.v2.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.protocol.EnvelopeCodec;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.session.PendingRequestRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class PlatformRequestServiceTest {
    private long clock;
    private final PendingRequestRegistry pending = new PendingRequestRegistry() {
        @Override protected long now() { return clock; }
    };
    private final DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
    private final DeviceSender sender = mock(DeviceSender.class);
    private final V2ProtocolProperties properties = new V2ProtocolProperties();
    private final com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2 capabilities =
            mock(com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2.class);
    private final PlatformRequestService requests;

    PlatformRequestServiceTest() {
        when(connections.isOnline("dev")).thenReturn(true);
        when(capabilities.businessAllowed("dev")).thenReturn(true);
        when(connections.currentGeneration("dev")).thenReturn(1L);
        when(connections.isCurrent("dev", 1L)).thenReturn(true);
        when(sender.sendControl(eq("dev"), any(), eq(1L))).thenReturn(true);
        requests = new PlatformRequestService(connections, pending, sender,
                new EnvelopeCodec(new com.fasterxml.jackson.databind.ObjectMapper()), properties,
                capabilities);
    }

    @Test
    void recordingRejectsReplacementButAllowsStopQueriesAndLights() {
        var audio = mock(com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.class);
        when(audio.directionOf("dev")).thenReturn(com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.UPLINK);
        requests.setAudioStreams(audio);
        assertEquals(ProtocolErrors.AUDIO_BUSY, requests.prepare("dev", V2Names.DISPLAY_SECTION_SET, Map.of(), 1000).result().join().error());
        assertEquals(ProtocolErrors.AUDIO_BUSY, requests.prepare("dev", "business.scenes.replace", Map.of(), 1000).result().join().error());
        assertEquals(ProtocolErrors.AUDIO_BUSY, requests.prepare("dev", "audio.resource.play", Map.of(), 1000).result().join().error());
        assertFalse(requests.prepare("dev", "audio.capture.stop", Map.of(), 1000).result().isDone());
        assertFalse(requests.prepare("dev", "display.info.get", Map.of(), 1000).result().isDone());
        assertFalse(requests.prepare("dev", "feedback.rgb.off", Map.of(), 1000).result().isDone());
    }

    @Test
    void blocksUiAndRgbModeBeforeHandshakeCompletes() {
        when(capabilities.businessAllowed("dev")).thenReturn(false);
        assertEquals(ProtocolErrors.NOT_READY, requests.send("dev", V2Names.DISPLAY_SECTION_SET,
                Map.of("type", "text_section", "text", "hi")).join().error());
        assertEquals(ProtocolErrors.NOT_READY, requests.send("dev", "feedback.rgb.set",
                Map.of("mode", "rainbow")).join().error());
        verify(sender, never()).sendControl(any(), any(), anyLong());
    }

    @Test
    void rejectsModeWhenCurrentUiSchemaIsMissing() {
        when(capabilities.businessAllowed("dev")).thenReturn(true);
        assertEquals(ProtocolErrors.UNSUPPORTED, requests.send("dev", "feedback.rgb.set",
                Map.of("mode", "rainbow")).join().error());
        verify(sender, never()).sendControl(any(), any(), anyLong());
    }

    @Test
    void sendsModeUnchangedAfterCurrentSchemaHandshake() {
        when(capabilities.businessAllowed("dev")).thenReturn(true);
        var ui = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("ui_schema_version", 4);
        when(capabilities.rawSchemaFor("dev", com.zwbd.agentnexus.sdui.v2.capability.SchemaKind.UI))
                .thenReturn(java.util.Optional.of(new com.zwbd.agentnexus.sdui.v2.capability.TerminalSchema(
                        com.zwbd.agentnexus.sdui.v2.capability.SchemaKind.UI, "current", new byte[]{1}, ui)));
        var result = requests.send("dev", "feedback.rgb.set", Map.of("mode", "chase", "r", 10));
        var frame = ArgumentCaptor.forClass(JsonNode.class);
        verify(sender).sendControl(eq("dev"), frame.capture(), eq(1L));
        assertEquals("chase", frame.getValue().path("body").path("mode").asText());
        requests.onResult("dev", frame.getValue().get("id").asText(), true, null);
        assertTrue(result.join().ok());
    }

    @Test
    void allRgbRequestsInvalidateOlderCleanupWithoutAddingWireFields() {
        var control = new RgbCommandControl();
        requests.setRgbControl(control);
        var first = control.capture(() -> requests.send("dev", "feedback.rgb.set", Map.of("r", 255)));
        requests.send("dev", "feedback.rgb.off", Map.of());
        assertEquals("skipped", control.ifCurrent("dev", first.token(), () -> "off", () -> "skipped"));
        var frames = ArgumentCaptor.forClass(JsonNode.class);
        verify(sender, times(2)).sendControl(eq("dev"), frames.capture(), eq(1L));
        assertFalse(frames.getValue().has("body"));
        assertFalse(frames.getValue().has("lightToken"));
    }

    @Test
    void rgbValidationHappensBeforeSendingAndInfiniteRepeatIsNotTranslated() {
        var validation = mock(com.zwbd.agentnexus.sdui.agent.AgentLightSequenceService.class);
        requests.setRgbValidation(validation);
        assertEquals("rgb_unsupported", requests.send("dev", "feedback.rgb.sequence.play", Map.of()).join().error());
        verifyNoInteractions(sender);
        when(validation.supports("dev", "feedback.rgb.sequence.play")).thenReturn(true);
        doThrow(new IllegalArgumentException("invalid pixels")).when(validation).preflightCommand("dev", "feedback.rgb.sequence.play", Map.of());
        assertEquals("invalid_request", requests.send("dev", "feedback.rgb.sequence.play", Map.of()).join().error());
        verifyNoInteractions(sender);
        var body = Map.<String, Object>of("repeat", 0, "frames", java.util.List.of(Map.of("duration_ms", 20, "pixels", java.util.Collections.nCopies(8, "#000000"))));
        requests.send("dev", "feedback.rgb.sequence.play", body);
        var frame = ArgumentCaptor.forClass(JsonNode.class);
        verify(sender).sendControl(eq("dev"), frame.capture(), eq(1L));
        assertEquals(0, frame.getValue().path("body").path("repeat").asInt(-1));
        assertEquals(3, frame.getValue().size());
    }

    private void expire() {
        clock += properties.getRequestTimeoutMs();
        requests.sweepTimeouts();
    }

    @Test
    void retriesStopWithSameIdAndAcceptsDelayedAcknowledgement() {
        var result = requests.send("dev", V2Names.AUDIO_CAPTURE_STOP, Map.of());
        expire();
        assertFalse(result.isDone());
        var frames = ArgumentCaptor.forClass(JsonNode.class);
        verify(sender, times(2)).sendControl(eq("dev"), frames.capture(), eq(1L));
        assertEquals(frames.getAllValues().get(0), frames.getAllValues().get(1));
        requests.onResult("dev", frames.getValue().get("id").asText(), true, null);
        assertTrue(result.join().ok());
        expire();
        assertEquals(0, requests.pendingCount());
        verify(sender, times(2)).sendControl(eq("dev"), any(), eq(1L));
    }

    @Test
    void exhaustsRetriesAndReturnsTimeout() {
        var result = requests.send("dev", V2Names.AUDIO_CAPTURE_STOP, Map.of());
        expire();
        expire();
        assertFalse(result.isDone());
        expire();
        assertTrue(result.join().isTimeout());
        assertEquals(0, requests.pendingCount());
        verify(sender, times(3)).sendControl(eq("dev"), any(), eq(1L));
    }

    @Test
    void neverRetriesStartOrToggle() {
        for (String name : new String[]{V2Names.AUDIO_CAPTURE_START, V2Names.AUDIO_CAPTURE_TOGGLE}) {
            var result = requests.send("dev", name, Map.of());
            expire();
            assertTrue(result.join().isTimeout());
        }
        verify(sender, times(2)).sendControl(eq("dev"), any(), eq(1L));
    }

    @Test
    void takeoverCancelsRetry() {
        var result = requests.send("dev", V2Names.AUDIO_CAPTURE_STOP, Map.of());
        requests.onConnectionTakenOver(new DeviceConnectionTakenOverEvent("dev", 1, 2));
        expire();
        assertEquals(ProtocolErrors.NOT_CONNECTED, result.join().error());
        verify(sender).sendControl(eq("dev"), any(), eq(1L));
    }

    @Test
    void changedGenerationPreventsResending() {
        var result = requests.send("dev", V2Names.AUDIO_CAPTURE_STOP, Map.of());
        when(connections.isCurrent("dev", 1L)).thenReturn(false);
        expire();
        assertEquals(ProtocolErrors.NOT_CONNECTED, result.join().error());
        verify(sender).sendControl(eq("dev"), any(), eq(1L));
    }

    @Test
    void explicitFailureIsNotRetried() {
        var result = requests.send("dev", V2Names.AUDIO_CAPTURE_STOP, Map.of());
        var frame = ArgumentCaptor.forClass(JsonNode.class);
        verify(sender).sendControl(eq("dev"), frame.capture(), eq(1L));
        requests.onResult("dev", frame.getValue().get("id").asText(), false, ProtocolErrors.UNSUPPORTED);
        expire();
        assertEquals(ProtocolErrors.UNSUPPORTED, result.join().error());
        verify(sender).sendControl(eq("dev"), any(), eq(1L));
    }

    @Test
    void failedRetrySendSettlesAndCleansPendingRequest() {
        var result = requests.send("dev", V2Names.AUDIO_CAPTURE_STOP, Map.of());
        when(sender.sendControl(eq("dev"), any(), eq(1L))).thenReturn(false);
        expire();
        assertEquals(ProtocolErrors.QUEUE_FULL, result.join().error());
        assertEquals(0, requests.pendingCount());
        expire();
        verify(sender, times(2)).sendControl(eq("dev"), any(), eq(1L));
    }

    @Test
    void retryCanBeDisabled() {
        properties.setAudioCaptureStopRetries(0);
        var result = requests.send("dev", V2Names.AUDIO_CAPTURE_STOP, Map.of());
        expire();
        assertTrue(result.join().isTimeout());
        verify(sender).sendControl(eq("dev"), any(), eq(1L));
    }
}
