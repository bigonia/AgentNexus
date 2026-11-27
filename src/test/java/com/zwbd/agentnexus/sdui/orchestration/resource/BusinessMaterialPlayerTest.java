package com.zwbd.agentnexus.sdui.orchestration.resource;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.resource.device.ResourceImageDisplayService;
import com.zwbd.agentnexus.sdui.v2.audio.AudioOperationControl;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BusinessMaterialPlayerTest {
    private final SdCommandService commands = mock(SdCommandService.class);
    private final AudioStreamService audio = mock(AudioStreamService.class);
    private final DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
    private final AudioOperationControl control = new AudioOperationControl();
    private final BusinessMaterialPlayer player = new BusinessMaterialPlayer(mock(BusinessMaterialService.class), commands,
            audio, control, connections, mock(ResourceImageDisplayService.class));
    private final String hash = "a".repeat(64);
    private final ValueArgument.Catalog input = new ValueArgument.Catalog("music", null,
            Map.of("sha256", hash, "type", "pcm_s16le", "size", 44164));

    @Test
    void acceptanceDoesNotCompleteStepAndTerminalFailureIsReported() throws Exception {
        var event = new CompletableFuture<com.fasterxml.jackson.databind.JsonNode>();
        var bound = new CountDownLatch(1);
        when(connections.currentGeneration("device")).thenReturn(1L);
        when(connections.isCurrent("device", 1)).thenReturn(true);
        when(audio.reserveResourcePlayback("device")).thenReturn(Optional.of("reservation"));
        when(audio.bindResourcePlayback("device", "reservation", "request")).thenAnswer(call -> { bound.countDown(); return true; });
        when(commands.executeAccepted(eq("device"), eq("audio.resource.play"), any(), eq("audio.resource.state"),
                eq(hash), anyLong(), eq(1L))).thenReturn(CompletableFuture.completedFuture(
                        new SdCommandService.AcceptedCommand("request", 1, true, null, event)));
        var execution = CompletableFuture.supplyAsync(() -> player.play("device", input));
        assertThat(bound.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(execution).isNotDone();
        event.complete(new ObjectMapper().readTree("{\"state\":\"failed\",\"error\":\"playback_failed\"}"));
        assertThatThrownBy(() -> execution.get(2, TimeUnit.SECONDS)).hasRootCauseMessage("playback_failed");
        verify(audio).releaseResourcePlayback("device", "request");
    }

    @Test
    void interruptionStopsOwnedLocalPlaybackBeforeReleasingAdmission() throws Exception {
        when(connections.currentGeneration("device")).thenReturn(1L);
        when(connections.isCurrent("device", 1)).thenReturn(true);
        when(audio.reserveResourcePlayback("device")).thenReturn(Optional.of("reservation"));
        when(audio.ownsResourcePlayback("device", "request")).thenReturn(true);
        when(audio.bindResourcePlayback("device", "reservation", "request")).thenAnswer(call -> {
            control.interrupt("device");
            return true;
        });
        when(commands.executeAccepted(eq("device"), anyString(), any(), anyString(), eq(hash), anyLong(), eq(1L)))
                .thenReturn(CompletableFuture.completedFuture(new SdCommandService.AcceptedCommand("request", 1, true,
                        null, new CompletableFuture<>())));
        when(commands.execute(eq("device"), eq("audio.resource.stop"), isNull(), eq("audio.resource.state"),
                isNull(), anyLong(), eq(1L))).thenReturn(CompletableFuture.completedFuture(
                        new SdCommandService.CommandOutcome("stop", 1, true, null,
                                new ObjectMapper().readTree("{\"state\":\"stopped\"}"))));
        assertThatThrownBy(() -> player.play("device", input)).hasMessageContaining("被中断");
        verify(commands).execute(eq("device"), eq("audio.resource.stop"), isNull(), anyString(), isNull(), anyLong(), eq(1L));
        verify(audio).releaseResourcePlayback("device", "request");
    }

    @Test
    void completesOnlyOnTerminalComplete() throws Exception {
        when(connections.currentGeneration("device")).thenReturn(1L);
        when(connections.isCurrent("device", 1)).thenReturn(true);
        when(audio.reserveResourcePlayback("device")).thenReturn(Optional.of("reservation"));
        when(audio.bindResourcePlayback("device", "reservation", "request")).thenReturn(true);
        when(commands.executeAccepted(eq("device"), anyString(), any(), anyString(), eq(hash), anyLong(), eq(1L)))
                .thenReturn(CompletableFuture.completedFuture(new SdCommandService.AcceptedCommand("request", 1, true,
                        null, CompletableFuture.completedFuture(new ObjectMapper().readTree("{\"state\":\"complete\"}")))));
        assertThat(player.play("device", input)).containsEntry("requestId", "request");
        verify(audio).releaseResourcePlayback("device", "request");
    }
}
