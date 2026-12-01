package com.zwbd.agentnexus.sdui.orchestration.catalog;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;

import java.util.List;
import java.util.Set;

/** Platform-owned mapping from terminal commands to user-facing capabilities. */
public final class CapabilityPackaging {
    public static final List<String> BUSINESS_ACTIONS = List.of("audio.record", "audio.play", "ui.show", "image.show", "canvas.play", "light.sequence", "display.canvas");

    private static final Set<String> INTERNAL = Set.of(
            "business.scenes.replace",
            "business.reset", "business.trigger", "display.page.show", "display.page.patch", "display.page.status",
            "device.schema.get", "device.schemas.ready", "business.interaction");
    private static final Set<String> DEBUG_ONLY = Set.of("system.reboot", "system.provisioning.start", "storage.format",
            "display.info.get", "display.image.status", "audio.playback.status",
            "display.lua.select", "display.lua.disable", "display.lua.status");
    private static final Set<String> PACKAGED = Set.of(
            "audio.capture.start", "audio.capture.stop", "audio.capture.toggle",
            "audio.playback.start", "audio.playback.stop", "display.section.set",
            "display.image.begin", "display.image.end", "display.canvas.open", "display.canvas.close");

    private CapabilityPackaging() { }

    /** Recipes with an implemented business runtime path. */
    public static List<String> businessRecipes(DeviceCapabilities schema) {
        return BUSINESS_ACTIONS.stream()
                .filter(capability -> supports(schema, capability)).toList();
    }

    public static boolean directCommandVisible(String name, boolean business) {
        return !INTERNAL.contains(name) && !PACKAGED.contains(name)
                && (!business || !DEBUG_ONLY.contains(name) && !name.startsWith("resource.")
                    && !name.startsWith("storage.") && !name.startsWith("audio.resource.")
                    && !name.startsWith("display.resource."));
    }

    public static boolean supports(DeviceCapabilities schema, String capability) {
        return supportsStreaming(schema, capability)
                || schema != null && "audio.play".equals(capability) && supportsLocalAudio(schema)
                || schema != null && "image.show".equals(capability) && hasRequest(schema, "display.resource.show");
    }

    public static boolean supports(DeviceCapabilities schema, FlowStep step) {
        boolean libraryInput = step.with().values().stream().anyMatch(value ->
                value instanceof ValueArgument.Catalog);
        if (!libraryInput) return supportsStreaming(schema, step.action());
        if (schema != null && schema.action("resource.consume") != null
                && schema.action("resource.consume").usableInBinding()
                && Set.of("audio.play", "image.show").contains(step.action())) return true;
        return schema != null && switch (step.action()) {
            case "audio.play" -> supportsLocalAudio(schema);
            case "image.show" -> hasRequest(schema, "display.resource.show");
            // 灯效作品折叠成资源后仍保留 creationId：设备不支持本地消费时由平台播放序列。
            case "light.sequence" -> hasRequest(schema, "feedback.rgb.sequence.play");
            default -> false;
        };
    }

    private static boolean supportsStreaming(DeviceCapabilities schema, String capability) {
        if (schema == null) return false;
        return switch (capability) {
            case "audio.play" -> has(schema, "audio.playback.start") && has(schema, "audio.playback.stop");
            case "ui.show" -> has(schema, "display.section.set");
            case "audio.record" -> has(schema, "audio.capture.start") && has(schema, "audio.capture.stop");
            case "image.show" -> has(schema, "display.image.begin") && has(schema, "display.image.end")
                    && has(schema, "display.info.get") && has(schema, "display.image.status")
                    && hasViewMode(schema, "image");
            case "light.sequence" -> hasRequest(schema, "feedback.rgb.sequence.play");
            case "display.canvas", "canvas.play" -> has(schema, "display.canvas.open") && has(schema, "display.canvas.close")
                    && hasViewMode(schema, "canvas");
            default -> false;
        };
    }

    private static boolean supportsLocalAudio(DeviceCapabilities schema) {
        return hasRequest(schema, "audio.resource.play") && hasRequest(schema, "audio.resource.stop");
    }

    private static boolean hasRequest(DeviceCapabilities schema, String name) {
        var action = schema.action(name);
        return action != null && action.usableIn() != null && action.usableIn().contains("request");
    }

    private static boolean has(DeviceCapabilities schema, String name) {
        return schema.action(name) != null;
    }

    private static boolean hasViewMode(DeviceCapabilities schema, String mode) {
        return schema.surface() != null && schema.surface().viewModes() != null
                && schema.surface().viewModes().contains(mode);
    }
}
