package com.zwbd.agentnexus.sdui.resource.creation;

import com.zwbd.agentnexus.sdui.agent.AgentCanvasRenderer;
import com.zwbd.agentnexus.sdui.orchestration.runtime.IndexedImageEncoder;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CanvasExecutionServiceTest {
    private final AgentCanvasRenderer renderer = mock(AgentCanvasRenderer.class);
    private final CapabilityQueryService capabilities = mock(CapabilityQueryService.class);
    private final DisplayCommandService display = mock(DisplayCommandService.class);
    private final TerminalSceneRegistry scenes = mock(TerminalSceneRegistry.class);
    private final CanvasExecutionService executor = new CanvasExecutionService(renderer, capabilities, display, scenes);
    private final Map<String, Object> content = Map.of("text", "hello", "colorBits", 1);

    @BeforeEach
    void capability() {
        var surface = new CapabilitySchemaV2.Surface(new CapabilitySchemaV2.ScreenSpec(128, 128, false),
                new CapabilitySchemaV2.UiSpec(List.of(), List.of("canvas"), Map.of()), null,
                new CapabilitySchemaV2.CanvasSpec(List.of("128x128"), List.of(1), 30), null);
        var schema = new CapabilitySchemaV2("lcd085.v3", "10", "board", List.of(), List.of(
                new CapabilitySchemaV2.ActionSpec("display.canvas.open", List.of(), List.of("request")),
                new CapabilitySchemaV2.ActionSpec("display.canvas.close", List.of(), List.of("request"))), surface);
        when(capabilities.schemaOf("device")).thenReturn(Optional.of(schema));
    }

    @Test
    void invalidRenderingNeverOpensOrReplacesDeviceCanvas() {
        when(renderer.render(content, 128, 128)).thenThrow(new IllegalArgumentException("frame invalid"));
        assertThatThrownBy(() -> executor.execute("device", content, "studio-scene", () -> { })).hasMessage("frame invalid");
        verifyNoInteractions(display);
    }

    @Test
    void studioSceneCanRenderWithoutAnAgentForegroundAndKeepsItsSceneIdentity() {
        var frame = new IndexedImageEncoder.IndexedFrame(128, 128, new int[]{0, 65535}, new byte[2048]);
        var rendered = new AgentCanvasRenderer.Rendered(128, 1, 128, 128, 10, List.of(frame), List.of(), List.of());
        when(renderer.render(content, 128, 128)).thenReturn(rendered);
        when(display.openCanvas(eq("device"), eq(128), eq(128), eq(2), eq(10), any(int[].class), eq("studio-scene")))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        when(display.sendCanvasFrameOrdered(eq("device"), any(byte[].class))).thenReturn(true);
        when(display.closeCanvas("device")).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        assertThat(executor.execute("device", content, "studio-scene", () -> { }).ok()).isTrue();
        verify(display).openCanvas(eq("device"), eq(128), eq(128), eq(2), eq(10), any(int[].class), eq("studio-scene"));
        verify(display).closeCanvas("device");
    }
}
