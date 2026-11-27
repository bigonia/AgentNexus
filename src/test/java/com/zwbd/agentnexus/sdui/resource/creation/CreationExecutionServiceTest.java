package com.zwbd.agentnexus.sdui.resource.creation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.agent.AgentLightSequenceService;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CreationExecutionServiceTest {
    private final CreationLibraryService library = mock(CreationLibraryService.class);
    private final AgentLightSequenceService lights = mock(AgentLightSequenceService.class);
    private final CanvasExecutionService canvas = mock(CanvasExecutionService.class);
    private final PlatformRequestService requests = mock(PlatformRequestService.class);
    private final AgentDeviceService devices = mock(AgentDeviceService.class);
    private final DeviceTaskExecutor lanes = mock(DeviceTaskExecutor.class);
    private final DeviceTenantScope tenants = mock(DeviceTenantScope.class);
    private final DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
    private final CreationExecutionService executor = new CreationExecutionService(library, new ObjectMapper(), lights, canvas,
            requests, devices, lanes, tenants, connections);
    private CreationEntity saved;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setup() {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "owner");
        saved = new CreationEntity(); saved.setId("fixed"); saved.setKind("light_sequence"); saved.setSha256("hash");
        saved.setContent(Map.of("repeat", 3, "frames", List.of(Map.of("duration_ms", 200, "pixels", List.of("#FF0000")))));
        when(library.require("fixed")).thenReturn(saved);
        when(devices.ownsDevice("device")).thenReturn(true);
        when(connections.currentGeneration("device")).thenReturn(7L);
        when(connections.isCurrent("device", 7L)).thenReturn(true);
        when(lanes.submit(eq("device"), anyString(), any())).thenAnswer(call -> CompletableFuture.completedFuture(((Supplier<?>) call.getArgument(2)).get()));
        when(tenants.callWith(eq("device"), any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(1)).get());
    }
    @AfterEach void clear() { GlobalContext.clear(); }

    @Test
    void overridesArePerExecutionAndVersionReferenceRemainsFixed() {
        var resolved = executor.resolve("fixed", "light_sequence", Map.of("repeat", 0));
        assertThat(resolved.content()).containsEntry("repeat", 0);
        assertThat(saved.getContent()).containsEntry("repeat", 3);
        assertThat(resolved.reference()).containsEntry("creationId", "fixed").containsEntry("contentSha256", "hash");
        assertThatThrownBy(() -> executor.resolve("fixed", "canvas", Map.of())).hasMessageContaining("类型");
        assertThatThrownBy(() -> executor.resolve("fixed", "light_sequence", Map.of("repeat", -1))).hasMessageContaining("repeat");
    }

    @Test
    void lightUsesOnlyTheExistingRequestReceiptAndPreservesOverrides() {
        var resolved = executor.resolve("fixed", "light_sequence", Map.of("repeat", 0));
        var prepared = mock(PlatformRequestService.PreparedRequest.class);
        when(requests.prepare("device", "feedback.rgb.sequence.play", resolved.content(), 10000)).thenReturn(prepared);
        when(prepared.result()).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        var result = executor.execute("device", resolved, "scene", () -> { });
        assertThat(result.ok()).isTrue();
        assertThat(result.detail()).containsEntry("creationId", "fixed")
                .containsEntry("confirmation", "command_processed_not_refresh_or_playback_end");
        verify(lights).preflight("device", resolved.content());
        verify(prepared).dispatch(); verifyNoInteractions(canvas);
        verify(requests).prepare("device", "feedback.rgb.sequence.play", resolved.content(), 10000);
        verifyNoMoreInteractions(requests);
    }

    @Test
    void connectionChangesDoNotReplayQueuedContentOnNewConnection() {
        var resolved = executor.resolve("fixed", "light_sequence", Map.of());
        when(connections.isCurrent("device", 7L)).thenReturn(false);
        assertThat(executor.execute("device", resolved, "scene", () -> { }).error()).isEqualTo("not_connected");
        verifyNoInteractions(requests, canvas);
    }

    @Test
    void ownershipAndKnownCapabilityPreflightAreIndependentOfExecution() {
        var resolved = executor.resolve("fixed", "light_sequence", Map.of());
        executor.preflight("device", resolved, true);
        verify(lights).preflightKnown("device", resolved.content());
        when(devices.ownsDevice("device")).thenReturn(false);
        assertThatThrownBy(() -> executor.execute("device", resolved, "scene", () -> { })).hasMessageContaining("当前用户");
        verifyNoInteractions(requests, lanes);
    }
    @Test
    void queuedValidationFailuresKeepTheirOriginalReason() {
        var resolved = executor.resolve("fixed", "light_sequence", Map.of());
        when(lanes.submit(eq("device"), anyString(), any())).thenReturn(CompletableFuture.failedFuture(new IllegalArgumentException("frame duration exceeds limit")));
        assertThatThrownBy(() -> executor.execute("device", resolved, "scene", () -> { }))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("frame duration exceeds limit");
        verifyNoInteractions(requests, canvas);
    }

}
