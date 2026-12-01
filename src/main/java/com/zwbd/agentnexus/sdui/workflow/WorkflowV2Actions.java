package com.zwbd.agentnexus.sdui.workflow;

import com.zwbd.agentnexus.sdui.agent.AgentOperationService;
import com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry;
import com.zwbd.agentnexus.sdui.orchestration.model.*;
import com.zwbd.agentnexus.sdui.orchestration.plan.PlanStep;
import com.zwbd.agentnexus.sdui.orchestration.runtime.InvocationScope;
import com.zwbd.agentnexus.sdui.orchestration.runtime.PlatformStepExecutor;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry;
import com.zwbd.agentnexus.sdui.v2.debug.DebugViewRequest;
import com.zwbd.agentnexus.sdui.v2.debug.PlatformRequestDispatcher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Explicit intent catalogue; never accepts an arbitrary terminal command. */
@Service
@RequiredArgsConstructor
public class WorkflowV2Actions {
    private final AgentOperationService operations;
    private final TerminalSceneService scenes;
    private final PlatformRequestDispatcher dispatcher;
    private final PlatformStepExecutor media;
    private final ProviderRegistry providers;
    private final com.zwbd.agentnexus.sdui.agent.AgentMaterialPreparationService preparation;

    private final com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService materials;

    private final com.zwbd.agentnexus.sdui.agent.AgentPlaybackLightService playbackLights;

    private com.zwbd.agentnexus.sdui.resource.creation.CreationExecutionService creations;

    @org.springframework.beans.factory.annotation.Autowired
    public void setCreations(com.zwbd.agentnexus.sdui.resource.creation.CreationExecutionService service) { this.creations = service; }

    private com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership screenOwnership;

    @org.springframework.beans.factory.annotation.Autowired
    public void setScreenOwnership(com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership ownership) { this.screenOwnership = ownership; }

    public static boolean creationAction(String action) { return action.equals("light.sequence") || action.equals("display.canvas"); }

    public com.zwbd.agentnexus.sdui.resource.creation.CreationExecutionService.Resolved resolveCreation(String action, Map<String, Object> args) {
        var overrides = new LinkedHashMap<String, Object>();
        for (String key : List.of("repeat", "brightness")) if (args.containsKey(key)) overrides.put(key, args.get(key));
        return creations.resolve((String) args.get("creationId"), action.equals("light.sequence") ? "light_sequence" : "canvas", overrides);
    }

    public void preflightCreation(String device, String action, Map<String, Object> args) {
        creations.preflight(device, resolveCreation(action, args), true);
    }

    public Map<String, Object> creationReference(String action, Map<String, Object> args) { return resolveCreation(action, args).reference(); }

    public record Spec(Map<String, Object> parameters, Map<String, String> outputs, String capability,
                       boolean device, String confirmation) { }
    public record Result(boolean ok, String error, Object detail, Map<String, Object> outputs) { }

    public static Map<String, Object> scalar(String type) { return Map.of("type", type); }
    public static Map<String, Object> integer(int min, int max) {
        return Map.of("type", "integer", "minimum", min, "maximum", max);
    }
    public static Map<String, Object> object(Map<String, Object> fields, String... required) {
        return Map.of("type", "object", "properties", fields, "required", List.of(required), "additionalProperties", false);
    }
    private static Map<String, Object> text() { return Map.of("type", "string", "minLength", 1, "maxLength", 8000); }
    public Map<String, Spec> specs() {
        var specs = new LinkedHashMap<String, Spec>();
        specs.put("display.text", new Spec(object(Map.of("text", text(), "title", text()), "text"), Map.of(), "ui.show", true, "terminal_ack"));
        specs.put("display.section", new Spec(object(Map.of("sectionType", text(), "fields", Map.of("type", "object"), "pageId", text(), "backPageId", text()), "sectionType", "fields"), Map.of(), "ui.show", true, "terminal_ack"));
        specs.put("light.set", new Spec(object(Map.of("r", integer(0,255), "g", integer(0,255), "b", integer(0,255), "brightness", integer(0,100), "mode", Map.of("type","string","enum",List.of("solid","blink","breathe","rainbow","chase"))), "r","g","b","brightness"), Map.of(), "feedback.rgb.set", true, "terminal_ack"));
        specs.put("light.sequence", new Spec(object(Map.of("creationId", Map.of("type", "string", "minLength", 1, "maxLength", 36),
                "repeat", integer(0, 65535), "brightness", integer(0, 100)), "creationId"), Map.of(), "feedback.rgb.sequence.play", true, "command_processed_not_playback_end"));
        specs.put("display.canvas", new Spec(object(Map.of("creationId", Map.of("type", "string", "minLength", 1, "maxLength", 36)), "creationId"),
                Map.of(), "canvas.play", true, "canvas_transferred_not_physical_display_confirmed"));
        specs.put("light.sequence.stop", new Spec(object(Map.of("end_action", Map.of("type", "string", "enum", List.of("hold", "off")))),
                Map.of(), "feedback.rgb.sequence.stop", true, "command_processed_noop_when_no_sequence"));
        specs.put("light.off", new Spec(object(Map.of()), Map.of(), "feedback.rgb.off", true, "terminal_ack"));
        specs.put("audio.speak", new Spec(object(Map.of("text", Map.of("type","string","minLength",1,"maxLength",500)), "text"), Map.of(), "audio.play", true, "transfer_ack_not_playback_end"));
        specs.put("audio.tone", new Spec(object(Map.of("tone", Map.of("type","string","enum",List.of("short","double","low"))), "tone"), Map.of(), "audio.play", true, "transfer_ack_not_playback_end"));
        specs.put("audio.record", new Spec(object(Map.of("durationMs", integer(100,30000)), "durationMs"), Map.of("audio", "audio"), "audio.record", true, "capture_stopped_and_audio_received"));
        specs.put("audio.transcribe", new Spec(object(Map.of("audio", Map.of("type","object","x-workflowType","audio")), "audio"), Map.of("text", "string"), "ai.stt", false, "provider_result"));
        specs.put("device.volume", new Spec(object(Map.of("value", integer(0,100)), "value"), Map.of(), "system.volume.set", true, "terminal_ack"));
        specs.put("device.brightness", new Spec(object(Map.of("value", integer(0,100)), "value"), Map.of(), "system.brightness.set", true, "terminal_ack"));
        specs.put("image.material", new Spec(object(Map.of("resourceId", text()), "resourceId"), Map.of(), "display.resource.show", true, "terminal_ack"));
        specs.put("audio.material", new Spec(object(Map.of("resourceId", text()), "resourceId"), Map.of(), "audio.resource.play", true, "playback_started_not_ended"));
        specs.put("audio.toggle_material", new Spec(object(Map.of("resourceId", text(),"lightWhilePlaying",Map.of("type","boolean")), "resourceId"), Map.of(), "audio.resource.play", true, "accepted_or_stopped"));
        specs.put("audio.replace_material", new Spec(object(Map.of("resourceId", text(),"lightWhilePlaying",Map.of("type","boolean")), "resourceId"), Map.of(), "audio.resource.play", true, "accepted_not_playback_end"));
        specs.put("display.return_list", new Spec(object(Map.of()), Map.of(), "ui.show", true, "terminal_ack"));
        specs.put("audio.stop", new Spec(object(Map.of()), Map.of(), "audio.resource.stop", true, "stopped_or_idle"));
        return specs;
    }

    public Map<String, Object> catalogue() {
        var result = new LinkedHashMap<String, Object>();
        specs().forEach((name, spec) -> result.put(name, Map.of("inputSchema", spec.parameters(), "outputs", spec.outputs(),
                "deviceRequired", spec.device(), "confirmation", spec.confirmation(),
                "providerAvailable", !List.of("audio.speak", "audio.transcribe").contains(name)
                        || providers.available(name.equals("audio.speak") ? "ai.tts" : "ai.stt"))));
        return result;
    }

    private Result attachPlaybackLight(String device,Map<String,Object> args,Result played) {
        if(played.ok() && Boolean.TRUE.equals(args.get("lightWhilePlaying")) && played.detail() instanceof Map<?,?> detail) {
            var light=scenes.playbackPresentation(device,() -> playbackLights.follow(device,(String)detail.get("playbackId")));
            var combined=new LinkedHashMap<String,Object>();detail.forEach((key,value) -> combined.put(String.valueOf(key),value));
            combined.put("light",light);
            return new Result(Boolean.TRUE.equals(light.get("ok")),Boolean.TRUE.equals(light.get("ok"))?null:String.valueOf(light.get("error")),combined,played.outputs());
        }
        return played;
    }

    public Result execute(String action, String device, Map<String, Object> args, String sceneId) {
        return execute(action, device, args, sceneId, () -> { });
    }

    public Result execute(String action, String device, Map<String, Object> args, String sceneId, Runnable checkpoint) {
        checkpoint.run();
        if (action.equals("audio.toggle_material")) {
            var toggled=scenes.playbackPresentation(device,() -> operations.stopMatchingMaterial(device,(String)args.get("resourceId")));
            if (!toggled.ok()) return from(toggled);
            if (Boolean.TRUE.equals(toggled.detail().get("matched"))) {
                playbackLights.stopFollowing(device);
                return from(toggled);
            }
            return execute("audio.replace_material",device,args,sceneId,checkpoint);
        }
        if (action.equals("audio.stop") || action.equals("audio.replace_material")) {
            if (action.equals("audio.replace_material")) {
                var material=materials.find((String)args.get("resourceId")).orElseThrow(() -> new IllegalArgumentException("素材不存在或不属于当前用户"));
                if (!"pcm_s16le".equals(material.resource().type())) throw new IllegalArgumentException("素材必须为音频");
            }
            if (action.equals("audio.stop")) {
                var stopped = scenes.playbackPresentation(device,
                        () -> from(operations.stopCurrentMaterial("workflow_v2", device)));
                if (stopped.ok()) playbackLights.stopFollowing(device);
                return stopped;
            }
            checkpoint.run();
            preparation.prepare(device,(String)args.get("resourceId"),checkpoint);
            checkpoint.run();
            Result played=null;
            for (int attempt=0;attempt<3;attempt++) {
                checkpoint.run();
                played=scenes.presentation(device,() -> from(operations.playMaterial("workflow_v2",device,(String)args.get("resourceId"))));
                // Replaced terminal workers may still be releasing buffers. Retry only an explicit rejection.
                if (played.ok() || !"resource_limit".equals(played.error())
                        || !(played.detail() instanceof Map<?,?> detail && "failed".equals(detail.get("state"))) || attempt==2) return attachPlaybackLight(device,args,played);
                try { java.util.concurrent.TimeUnit.MILLISECONDS.sleep(200L*(attempt+1)); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("切歌等待被中断，未继续重试"); }
            }
            return played;
        }
        if (action.equals("audio.transcribe")) return transcribe(args.get("audio"));
        if (action.equals("image.material") || action.equals("audio.material")) {
            preparation.prepare(device, (String) args.get("resourceId"), checkpoint);
        }
        checkpoint.run();
        java.util.function.Supplier<Result> work=() -> switch (action) {
            case "display.text", "display.section", "display.return_list" -> {
                String template = action.equals("display.text") ? "text_section" : (String) args.get("sectionType");
                @SuppressWarnings("unchecked") Map<String,Object> fields = action.equals("display.text")
                        ? Map.of("title", args.getOrDefault("title", ""), "text", args.get("text")) : (Map<String,Object>) args.get("fields");
                Map<String, Object> section = new java.util.LinkedHashMap<>(Map.of("sectionId", "wf2-display", "sectionType", template, "fields", fields));
                if (args.containsKey("pageId")) section.put("pageId", args.get("pageId"));
                if (args.containsKey("backPageId")) section.put("backPageId", args.get("backPageId"));
                java.util.function.Supplier<AgentOperationService.AgentResult> publish=() -> dispatcher.ordinaryOperation(() -> {
                            var sent = dispatcher.publishView(device, new DebugViewRequest("section",
                                    section,
                                    sceneId, null, null, null));
                            return new AgentOperationService.AgentResult(sent.ok(), action, device, sent.error(), null, Map.of("confirmation", "terminal_ack"));
                        });
                var result=action.equals("display.return_list")
                        ? scenes.deviceOperation(device,true,publish)
                        : scenes.deviceOperation(device,true,publish);
                if (result.ok()) scenes.presentationLifetime(device, 0, null);
                yield from(result);
            }
            case "light.sequence", "display.canvas" -> {
                var resolved = resolveCreation(action, args);
                var outcome = scenes.deviceOperation(device, action.equals("display.canvas"), () -> {
                    var sent = creations.execute(device, resolved, sceneId, checkpoint);
                    return new AgentOperationService.AgentResult(sent.ok(), action, device, sent.error(), null, sent.detail());
                });
                if (outcome.ok() && action.equals("display.canvas")) {
                    if (screenOwnership != null) screenOwnership.clear(device);
                    scenes.presentationLifetime(device, 0, null);
                }
                yield from(outcome);
            }
            case "light.sequence.stop" -> from(operations.stopLightSequence("workflow_v2", device, (String) args.getOrDefault("end_action", "hold")));
            case "light.set" -> from(operations.light("workflow_v2", device, number(args,"r"),number(args,"g"),number(args,"b"),number(args,"brightness"),(String)args.get("mode")));
            case "light.off" -> from(operations.lightOff("workflow_v2",device));
            case "audio.speak" -> from(operations.speak("workflow_v2",device,(String)args.get("text")));
            case "audio.tone" -> from(operations.tone("workflow_v2",device,(String)args.get("tone")));
            case "device.volume" -> from(operations.setVolume("workflow_v2",device,number(args,"value")));
            case "device.brightness" -> from(operations.setBrightness("workflow_v2",device,number(args,"value")));
            case "image.material" -> {
                var result = operations.showMaterial("workflow_v2",device,(String)args.get("resourceId"));
                if (result.ok()) scenes.presentationLifetime(device, 0, null);
                yield from(result);
            }
            case "audio.material" -> from(operations.playMaterial("workflow_v2",device,(String)args.get("resourceId")));
            case "audio.record" -> record(device, number(args,"durationMs"));
            default -> throw new IllegalArgumentException("不支持的自动化动作");
        };
        return scenes.businessPresentation(device,work);
    }

    private Result record(String device, int duration) {
        var scope = new InvocationScope();
        try {
            var step = new FlowStep(DeviceRole.LOCAL, "audio.record",
                    Map.of("mode", new ValueArgument.Literal("timed"), "duration_ms", new ValueArgument.Literal(duration)),
                    Map.of("result", ValueReference.of("recorded")), null, Map.of());
            var result = media.execute(device, PlanStep.platform(step,"wf2",0,"音频处理"), scope, null, null, null);
            return new Result(result.ok(), result.error(), result.detail(), result.ok()
                    ? Map.of("audio", scope.get("recorded").orElseThrow(() -> new IllegalStateException("录音没有产出音频"))) : Map.of());
        } finally { scope.clear(); }
    }

    private Result transcribe(Object audio) {
        var scope = new InvocationScope();
        scope.put("audio",audio);
        try {
            var step = new FlowStep(null,"ai.stt",Map.of("audio",new ValueArgument.Reference(ValueReference.of("audio"))),
                    Map.of("text",ValueReference.of("text")),null,Map.of());
            var result = media.execute(null,PlanStep.platform(step,"wf2",0,"音频处理"),scope,null,null,null);
            return new Result(result.ok(),result.error(),result.detail(),result.ok()
                    ? Map.of("text",scope.get("text").orElseThrow()) : Map.of());
        } finally { scope.clear(); }
    }
    private static int number(Map<String,Object> args,String name) { return ((Number)args.get(name)).intValue(); }
    private static Result from(AgentOperationService.AgentResult result) {
        var detail = new LinkedHashMap<String, Object>(result.detail() == null ? Map.of() : result.detail());
        if (result.reason() != null) detail.put("reason", result.reason());
        return new Result(result.ok(), result.error(), detail, Map.of());
    }
}
