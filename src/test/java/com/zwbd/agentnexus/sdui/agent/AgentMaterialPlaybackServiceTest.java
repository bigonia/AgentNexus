package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.resource.device.ResourceConsumptionService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncService;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AgentMaterialPlaybackServiceTest {
    private final ResourceConsumptionService consumption = mock(ResourceConsumptionService.class);
    private final ResourceSyncService jobs = mock(ResourceSyncService.class);
    private final AudioStreamService audio = mock(AudioStreamService.class);
    private final DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
    private final AgentMaterialPlaybackService service = new AgentMaterialPlaybackService(consumption, jobs, audio, connections);

    private String start() {
        when(connections.currentGeneration("A")).thenReturn(3L);
        when(consumption.playAdmitted(eq("A"), eq("hash"), anyLong())).thenReturn(CompletableFuture.completedFuture(
                new ResourceConsumptionService.ConsumptionResult("terminal-request", 3, true, false, "accepted", null, null, null)));
        return service.start("A", "hash", 44100, "client", "session").requestId();
    }

    @Test
    void acceptanceHasAnOpaqueHandleAndDoesNotClaimCompletion() {
        String id = start();
        assertThat(id).isNotEqualTo("terminal-request");
        assertThat(service.status("A", id, "client", "session")).containsEntry("state", "accepted");
    }

    @Test
    void anotherSessionCannotObserveOrStopThePlayback() {
        String id = start();
        assertThatThrownBy(() -> service.status("A", id, "client", "new-session")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.stop("A", id, "other-client", "session")).isInstanceOf(IllegalArgumentException.class);
        verify(consumption, never()).stopAdmitted(anyString(), anyString(), anyLong(), anyLong());
    }

    @Test
    void stopUsesTheOriginalTerminalRequestAndConnectionGeneration() {
        String id = start();
        when(consumption.stopAdmitted("A", "terminal-request", 3, 5000L)).thenReturn(CompletableFuture.completedFuture(
                new ResourceConsumptionService.ConsumptionResult("stop", 3, true, true, "stopped", null, null, null)));
        assertThat(service.stop("A", id, "client", "session").state()).isEqualTo("stopped");
        verify(consumption).stopAdmitted("A", "terminal-request", 3, 5000L);
    }

    @Test
    void oldHandleCannotStopASubsequentPlayback() {
        String old = start();
        String current = start();
        assertThat(old).isNotEqualTo(current);
        assertThatThrownBy(() -> service.stop("A", old, "client", "session")).isInstanceOf(IllegalArgumentException.class);
        verify(consumption, never()).stopAdmitted(anyString(), anyString(), anyLong(), anyLong());
    }

    @Test
    void unknownStartRetainsAQueryableHandle() {
        when(consumption.playAdmitted(anyString(), anyString(), anyLong())).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("lost result")));
        var started = service.start("A", "hash", 44100, "client", "session");
        assertThat(started.accepted()).isFalse();
        assertThat(service.status("A", started.requestId(), "client", "session")).containsEntry("state", "unknown");
    }
}
