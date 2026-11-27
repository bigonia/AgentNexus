package com.zwbd.agentnexus.sdui.v2.audio;

import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AudioCommandServiceTest {

    private static final String DEVICE = "device-1";
    private PlatformRequestService requests;
    private AudioStreamService streams;
    private AudioCommandService audio;
    private AudioOperationControl control;

    @BeforeEach
    void setUp() {
        requests = mock(PlatformRequestService.class);
        streams = new AudioStreamService(new V2ProtocolProperties(), List.of());
        audio = new AudioCommandService(streams, requests, mock(DeviceSender.class));
        control = new AudioOperationControl();
        audio.setControl(control);
    }

    @Test
    void exceptionalStartRequestReleasesLocalDownlinkState() {
        when(requests.send(eq(DEVICE), eq("audio.playback.start"), any()))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("transport failed")));

        var result = audio.startDownlink(DEVICE).join();

        assertEquals(ProtocolErrors.TIMEOUT, result.error());
        assertEquals(AudioStreamService.Direction.NONE, streams.directionOf(DEVICE));
    }

    @Test
    void rejectedStopKeepsLocalStreamActiveUntilNormalTimeoutCleanup() {
        streams.start(DEVICE, AudioStreamService.Direction.DOWNLINK);
        when(requests.send(eq(DEVICE), eq("audio.playback.stop"), org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("invalid_value")));

        var result = audio.stopDownlink(DEVICE).join();

        assertEquals("invalid_value", result.error());
        assertEquals(AudioStreamService.Direction.DOWNLINK, streams.directionOf(DEVICE));
    }

    @Test
    void acceptedStopDeclaresDownlinkDirectionAndClearsLocalState() {
        streams.start(DEVICE, AudioStreamService.Direction.DOWNLINK);
        when(requests.send(eq(DEVICE), eq("audio.playback.stop"), org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));

        var result = audio.stopDownlink(DEVICE).join();

        assertEquals(true, result.ok());
        assertEquals(AudioStreamService.Direction.NONE, streams.directionOf(DEVICE));
        verify(requests).send(DEVICE, "audio.playback.stop", null);
    }

    @Test
    void repeatedDownlinkStartSendsReplacementRequest() {
        streams.start(DEVICE, AudioStreamService.Direction.DOWNLINK);

        when(requests.send(eq(DEVICE), eq("audio.playback.start"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        var result = audio.startDownlink(DEVICE).join();
        assertEquals(true, result.ok());
        verify(requests).send(eq(DEVICE), eq("audio.playback.start"), any());
    }
    @Test
    void obsoleteProducerCannotStopOrAbortReplacementPlayback() {
        when(requests.send(eq(DEVICE), eq("audio.playback.start"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        audio.startDownlink(DEVICE).join();
        Object previous = control.version(DEVICE);
        audio.startDownlink(DEVICE).join();

        assertEquals("cancelled", audio.stopDownlink(DEVICE, false, previous).join().error());
        assertEquals("cancelled", audio.abortDownlink(DEVICE, "old_failure", previous).join().error());
        verify(requests, never()).send(eq(DEVICE), eq("audio.playback.stop"), any());
        assertEquals(AudioStreamService.Direction.DOWNLINK, streams.directionOf(DEVICE));
    }

    @Test
    void lateStopAcknowledgementDoesNotClearANewerPlayback() {
        var stop = new CompletableFuture<PlatformRequestService.Outcome>();
        streams.start(DEVICE, AudioStreamService.Direction.DOWNLINK);
        when(requests.send(eq(DEVICE), eq("audio.playback.stop"), org.mockito.ArgumentMatchers.isNull()))
                .thenReturn(stop);
        var stopping = audio.stopDownlink(DEVICE);
        when(requests.send(eq(DEVICE), eq("audio.playback.start"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        audio.startDownlink(DEVICE).join();
        stop.complete(PlatformRequestService.Outcome.success());

        assertEquals(true, stopping.join().ok());
        assertEquals(AudioStreamService.Direction.DOWNLINK, streams.directionOf(DEVICE));
    }

    @Test
    void rejectedNetworkStartRestoresThePreviousSdPlaybackOwner() {
        String reservation = streams.reserveResourcePlayback(DEVICE).orElseThrow();
        streams.bindResourcePlayback(DEVICE, reservation, "sd-playback");
        when(requests.send(eq(DEVICE), eq("audio.playback.start"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("busy")));

        assertEquals("busy", audio.startDownlink(DEVICE).join().error());
        assertEquals("sd-playback", streams.resourcePlaybackOwner(DEVICE).orElseThrow());
        assertEquals(AudioStreamService.Direction.NONE, streams.directionOf(DEVICE));
    }

    @Test
    void delayedFailureFromAnOldStartDoesNotAbortTheReplacement() {
        var oldStart = new CompletableFuture<PlatformRequestService.Outcome>();
        when(requests.send(eq(DEVICE), eq("audio.playback.start"), any())).thenReturn(oldStart,
                CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        var previous = audio.startDownlink(DEVICE);
        assertEquals(true, audio.startDownlink(DEVICE).join().ok());
        oldStart.complete(PlatformRequestService.Outcome.failure("busy"));

        assertEquals("cancelled", previous.join().error());
        assertEquals(AudioStreamService.Direction.DOWNLINK, streams.directionOf(DEVICE));
    }

    @Test
    void immediateCancelStillReachesTheTerminalAfterLocalInputHasEnded() {
        streams.start(DEVICE, AudioStreamService.Direction.DOWNLINK);
        streams.stop(DEVICE);
        when(requests.send(DEVICE, "audio.playback.stop", Map.of("immediate", true)))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        assertEquals(true, audio.stopDownlink(DEVICE, true).join().ok());
        verify(requests).send(DEVICE, "audio.playback.stop", Map.of("immediate", true));
    }

    @Test
    void aSourceSpecificNetworkStopCannotClearLocalCaptureState() {
        streams.start(DEVICE, AudioStreamService.Direction.UPLINK);
        when(requests.send(DEVICE, "audio.playback.stop", Map.of("immediate", true)))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        audio.stopDownlink(DEVICE, true).join();
        assertEquals(AudioStreamService.Direction.UPLINK, streams.directionOf(DEVICE));
    }

}
