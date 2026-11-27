package com.zwbd.agentnexus.sdui.resource.creation;

import com.zwbd.agentnexus.sdui.agent.AgentCanvasRenderer;
import com.zwbd.agentnexus.sdui.orchestration.catalog.CapabilityPackaging;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.V2CapabilityProjection;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** Shared render, capability preflight and ordered transport, independent of Agent tools and sessions. */
@Service
@RequiredArgsConstructor
public class CanvasExecutionService {
    private final AgentCanvasRenderer renderer;
    private final CapabilityQueryService capabilities;
    private final DisplayCommandService display;
    private final TerminalSceneRegistry scenes;

    public AgentCanvasRenderer.Rendered prepare(String device, Map<String, Object> content, boolean known) {
        var schema = (known ? capabilities.knownSchemaOf(device) : capabilities.schemaOf(device))
                .orElseThrow(() -> new IllegalArgumentException("设备能力未同步"));
        if (!CapabilityPackaging.supports(V2CapabilityProjection.from(schema), "canvas.play")
                || schema.surface() == null || schema.surface().screen() == null || schema.surface().canvas() == null)
            throw new IllegalArgumentException("设备不支持Canvas");
        var surface = schema.surface();
        int resolution = AgentCanvasRenderer.integer(content.getOrDefault("resolution", 128), "resolution");
        int bits = AgentCanvasRenderer.integer(content.getOrDefault("colorBits", 4), "colorBits");
        if (surface.canvas().resolutions() == null || !surface.canvas().resolutions().contains(resolution + "x" + resolution)
                || !surface.canvas().resolutions().contains(surface.screen().width() + "x" + surface.screen().height())
                || surface.canvas().colorBits() == null || !surface.canvas().colorBits().contains(bits))
            throw new IllegalArgumentException("目标设备不支持所选Canvas分辨率或色深");
        var rendered = renderer.render(content, surface.screen().width(), surface.screen().height());
        if (rendered.frames().size() > 1 && surface.canvas().maxFps() != null && rendered.fps() > surface.canvas().maxFps())
            throw new IllegalArgumentException("fps超出设备上限");
        return rendered;
    }

    /** Caller holds the device execution lane and supplies its own scene identity and cancellation checkpoints. */
    public ContentExecutionResult execute(String device, Map<String, Object> content, String sceneId, Runnable checkpoint) {
        var rendered = prepare(device, content, false);
        checkpoint.run();
        var first = rendered.frames().get(0);
        var opened = display.openCanvas(device, first.width(), first.height(), first.palette().length,
                rendered.fps(), first.palette(), sceneId).join();
        if (!opened.ok()) return ContentExecutionResult.failure(opened.error(), "Canvas打开未确认");
        ContentExecutionResult failed = null;
        try {
            for (int i = 0; i < rendered.frames().size(); i++) {
                checkpoint.run();
                if (!display.sendCanvasFrameOrdered(device, rendered.frames().get(i).bytes())) {
                    failed = ContentExecutionResult.failure("canvas_transfer_failed", "Canvas帧发送失败"); break;
                }
                if (i + 1 < rendered.frames().size()) Thread.sleep((long) Math.ceil(1000.0 / rendered.fps()));
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            failed = ContentExecutionResult.failure("interrupted", "Canvas发送被中断");
        } finally {
            var closed = display.closeCanvas(device).join();
            if (failed == null && !closed.ok()) failed = ContentExecutionResult.failure(closed.error(), "Canvas关闭未确认");
        }
        if (failed != null) return failed;
        var foreground = scenes.foreground(device);
        if (foreground != null) foreground.section = null;
        var detail = new LinkedHashMap<>(rendered.detail(false));
        detail.put("confirmation", "canvas_transferred_not_physical_display_confirmed");
        return ContentExecutionResult.success(detail);
    }
}
