package com.zwbd.agentnexus.sdui.resource.device;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncJobService;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.debug.PlatformRequestDispatcher;
import com.zwbd.agentnexus.sdui.v2.display.DisplaySessionService;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ResourceConsumptionRecoveryTest {
    private final AudioStreamService audio = new AudioStreamService(new V2ProtocolProperties(), List.of());
    private final SdCommandService commands = mock(SdCommandService.class);
    private final DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
    private final PlatformRequestDispatcher debug = mock(PlatformRequestDispatcher.class);
    private final ResourceConsumptionService service = new ResourceConsumptionService(mock(DeviceResourceService.class),
            commands, mock(DeviceTenantScope.class), mock(ResourceSyncJobService.class), connections, audio, new com.zwbd.agentnexus.sdui.v2.audio.AudioOperationControl(),
            debug, mock(TerminalSceneService.class), new DisplaySessionService(), mock(DeviceSender.class),
            mock(com.zwbd.agentnexus.sdui.v2.display.NetworkImageService.class),
            mock(com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver.class));

    @Test
    void confirmedIdleReleasesAnOrphanedReservationAfterTerminalRestart() throws Exception {
        reserve("old");
        when(connections.isCurrent("device", 1)).thenReturn(true);
        when(commands.execute(eq("device"), eq("audio.resource.status"), isNull(), anyString(), isNull(), anyLong()))
                .thenReturn(CompletableFuture.completedFuture(idle()));
        service.audioStatus("device", 1000L).join();
        assertThat(audio.hasResourcePlayback("device")).isFalse();
    }

    @Test
    void lateIdleQueryDoesNotReleaseANewerPlaybackOwner() throws Exception {
        reserve("old");
        var response = new CompletableFuture<SdCommandService.CommandOutcome>();
        when(connections.isCurrent("device", 1)).thenReturn(true);
        when(commands.execute(eq("device"), anyString(), isNull(), anyString(), isNull(), anyLong())).thenReturn(response);
        var pending = service.audioStatus("device", 1000L);
        audio.releaseResourcePlayback("device", "old");
        reserve("new");
        response.complete(idle());
        pending.join();
        assertThat(audio.ownsResourcePlayback("device", "new")).isTrue();
    }

    @Test
    void stoppingTheSdSourceDoesNotInterruptANetworkProducer() throws Exception {
        audio.start("device", AudioStreamService.Direction.DOWNLINK);
        when(debug.onDevice(eq("device"), any())).thenAnswer(call -> ((java.util.function.Supplier<?>) call.getArgument(1)).get());
        when(connections.currentGeneration("device")).thenReturn(1L);
        when(connections.isCurrent("device", 1L)).thenReturn(true);
        when(commands.execute(eq("device"), eq("audio.resource.stop"), isNull(), anyString(), isNull(), anyLong(), eq(1L)))
                .thenReturn(CompletableFuture.completedFuture(new SdCommandService.CommandOutcome("stop", 1L, true, null,
                        new ObjectMapper().readTree("{\"state\":\"stopped\",\"origin_request_id\":null}"))));
        service.stop("device", 1000L).join();
        assertThat(audio.directionOf("device")).isEqualTo(AudioStreamService.Direction.DOWNLINK);
        verify(debug, never()).signalAudioReplacement("device");
    }

    private void reserve(String request) {
        String reservation = audio.reserveResourcePlayback("device").orElseThrow();
        audio.bindResourcePlayback("device", reservation, request);
    }

    private SdCommandService.CommandOutcome idle() throws Exception {
        return new SdCommandService.CommandOutcome("query", 1, true, null,
                new ObjectMapper().readTree("{\"state\":\"idle\"}"));
    }
}
