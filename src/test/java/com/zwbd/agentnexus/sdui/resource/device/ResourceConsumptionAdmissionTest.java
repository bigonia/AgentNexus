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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ResourceConsumptionAdmissionTest {
    private final DeviceResourceService resources = mock(DeviceResourceService.class);
    private final SdCommandService commands = mock(SdCommandService.class);
    private final DeviceTenantScope tenants = mock(DeviceTenantScope.class);
    private final ResourceSyncJobService jobs = mock(ResourceSyncJobService.class);
    private final DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
    private final AudioStreamService audio = new AudioStreamService(new V2ProtocolProperties(), List.of());
    private final ResourceConsumptionService service = new ResourceConsumptionService(resources, commands, tenants, jobs,
            connections, audio, new com.zwbd.agentnexus.sdui.v2.audio.AudioOperationControl(), mock(PlatformRequestDispatcher.class), mock(TerminalSceneService.class), new DisplaySessionService(), mock(DeviceSender.class),
            mock(com.zwbd.agentnexus.sdui.v2.display.NetworkImageService.class),
            mock(com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver.class));

    @BeforeEach
    void runtime() {
        when(connections.currentGeneration("A")).thenReturn(3L);
        when(connections.isCurrent("A", 3)).thenReturn(true);
        when(tenants.callWith(eq("A"), any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(1)).get());
        doAnswer(call -> { ((Runnable) call.getArgument(1)).run(); return null; }).when(tenants).runWith(eq("A"), any());
        when(resources.snapshot("A")).thenReturn(new DeviceResourceService.DeviceResourcesView("A", true, true, "ready",
                1000L, 500L, Map.of(), 1L, null, true, null, true, null, 1,
                List.of(new DeviceResourceService.ObservedResourceView("hash", "pcm_s16le", 44100, true, "music", "Music", "", List.of(), Map.of(), false))));
        when(jobs.createPlayback(anyString(), anyString(), anyLong(), anyLong(), anyString(), anyString())).thenReturn(
                new ResourceSyncJobService.JobView("job", "A", "music", "playback", "hash", "pcm_s16le", 44100L,
                        "running", "accepted", 0L, null, 0, 3L, Map.of(), null, false, false, 0, null, null, null, null));
    }

    @Test
    void timeoutRetainsTheOriginalIdentityForAConfirmedSourceStop() throws Exception {
        when(commands.executeAccepted(eq("A"), eq("audio.resource.play"), any(), anyString(), eq("hash"), anyLong(), eq(3L)))
                .thenReturn(CompletableFuture.completedFuture(new SdCommandService.AcceptedCommand("origin", 3, false,
                        "timeout", CompletableFuture.completedFuture(null))));
        var played = service.playAdmitted("A", "hash", 20000L).join();
        assertThat(played.state()).isEqualTo("unknown");
        assertThat(audio.ownsResourcePlayback("A", "origin")).isTrue();
        when(commands.execute(eq("A"), eq("audio.resource.stop"), isNull(), anyString(), isNull(), anyLong(), eq(3L)))
                .thenReturn(CompletableFuture.completedFuture(new SdCommandService.CommandOutcome("stop", 3, true, null,
                        new ObjectMapper().readTree("{\"state\":\"stopped\",\"origin_request_id\":\"origin\"}"))));
        service.stopAdmitted("A", "origin", 3, 5000L).join();
        assertThat(audio.hasResourcePlayback("A")).isFalse();
    }

    @Test
    void staleConnectionOrForeignAudioOwnerCannotBeStopped() {
        var reservation = audio.reserveResourcePlayback("A").orElseThrow();
        audio.bindResourcePlayback("A", reservation, "business-owner");
        assertThatThrownBy(() -> service.stopAdmitted("A", "agent-owner", 3, 5000L)).isInstanceOf(IllegalArgumentException.class);
        when(connections.isCurrent("A", 3)).thenReturn(false);
        assertThatThrownBy(() -> service.stopAdmitted("A", "business-owner", 3, 5000L)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(commands);
    }

    @Test
    void failedStopPreservesAdmission() throws Exception {
        var reservation = audio.reserveResourcePlayback("A").orElseThrow();
        audio.bindResourcePlayback("A", reservation, "origin");
        when(commands.execute(eq("A"), anyString(), isNull(), anyString(), isNull(), anyLong(), eq(3L)))
                .thenReturn(CompletableFuture.completedFuture(new SdCommandService.CommandOutcome("stop", 3, false, "timeout", null)));
        service.stopAdmitted("A", "origin", 3, 5000L).join();
        assertThat(audio.ownsResourcePlayback("A", "origin")).isTrue();
    }
    @Test
    void aLateStopResultCannotReleaseAReplacementPlayback() throws Exception {
        var reservation = audio.reserveResourcePlayback("A").orElseThrow();
        audio.bindResourcePlayback("A", reservation, "origin");
        var pending = new CompletableFuture<SdCommandService.CommandOutcome>();
        when(commands.execute(eq("A"), anyString(), isNull(), anyString(), isNull(), anyLong(), eq(3L))).thenReturn(pending);
        var stopping = service.stopAdmitted("A", "origin", 3, 5000L);
        audio.releaseResourcePlayback("A", "origin");
        String replacement = audio.reserveResourcePlayback("A").orElseThrow();
        audio.bindResourcePlayback("A", replacement, "new-origin");
        pending.complete(new SdCommandService.CommandOutcome("stop", 3, true, null,
                new ObjectMapper().readTree("{\"state\":\"stopped\",\"origin_request_id\":\"origin\"}")));
        stopping.join();
        assertThat(audio.ownsResourcePlayback("A", "new-origin")).isTrue();
    }

}
