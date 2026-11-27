package com.zwbd.agentnexus.sdui.resource.creation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.agent.AgentInputValidator;
import com.zwbd.agentnexus.sdui.agent.AgentLightSequenceService;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** One content resolution and execution path for Agent, workflows and Studio; no Agent tool calls. */
@Service
@RequiredArgsConstructor
public class CreationExecutionService {
    public record Resolved(String id, String kind, String sha256, Map<String, Object> content) {
        public Map<String, Object> reference() { return Map.of("creationId", id, "kind", kind, "contentSha256", sha256); }
    }
    private final CreationLibraryService library;
    private final ObjectMapper mapper;
    private final AgentLightSequenceService lights;
    private final CanvasExecutionService canvas;
    private final PlatformRequestService requests;
    private final AgentDeviceService devices;
    private final DeviceTaskExecutor lanes;
    private final DeviceTenantScope tenants;
    private final com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry connections;

    @SuppressWarnings("unchecked")
    public Resolved resolve(String id, String kind, Map<String, Object> overrides) {
        var saved = library.require(id);
        if (!kind.equals(saved.getKind())) throw new IllegalArgumentException("作品类型必须为 " + kind);
        var properties = kind.equals("light_sequence") ? Map.of("brightness", integer(0, 100), "repeat", integer(0, 65535)) : Map.of();
        AgentInputValidator.validate(overrides, Map.of("type", "object", "properties", properties, "additionalProperties", false), "overrides");
        Map<String, Object> content = mapper.convertValue(mapper.valueToTree(saved.getContent()), LinkedHashMap.class);
        content.putAll(overrides);
        if (kind.equals("light_sequence")) lights.validate(content);
        return new Resolved(saved.getId(), kind, saved.getSha256(), content);
    }

    public void preflight(String device, Resolved content, boolean known) {
        if (!devices.ownsDevice(device)) throw new IllegalArgumentException("设备不存在或不属于当前用户");
        if (content.kind().equals("light_sequence")) {
            if (known) lights.preflightKnown(device, content.content());
            else lights.preflight(device, content.content());
        } else if (content.kind().equals("canvas")) canvas.prepare(device, content.content(), known);
        else throw new IllegalArgumentException("不支持的作品类型");
    }

    public ContentExecutionResult execute(String device, Resolved content, String sceneId, Runnable checkpoint) {
        if (!devices.ownsDevice(device)) throw new IllegalArgumentException("设备不存在或不属于当前用户");
        long generation = connections.currentGeneration(device);
        String owner = GlobalContext.getUserId();
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        try {
            return lanes.submit(device, "creation.execute", () -> tenants.callWith(device, () -> {
                if (!java.util.Objects.equals(owner, GlobalContext.getUserId())) throw new IllegalArgumentException("设备归属已变化");
                if (!connections.isCurrent(device, generation)) return ContentExecutionResult.failure("not_connected", "设备连接已变化，未继续执行作品");
                var previous = SecurityContextHolder.getContext();
                var context = SecurityContextHolder.createEmptyContext(); context.setAuthentication(authentication);
                SecurityContextHolder.setContext(context);
                try {
                    checkpoint.run();
                    ContentExecutionResult result;
                    if (content.kind().equals("canvas")) result = canvas.execute(device, content.content(), sceneId, checkpoint);
                    else {
                        preflight(device, content, false);
                        checkpoint.run();
                        var request = requests.prepare(device, "feedback.rgb.sequence.play", content.content(), 10000);
                        request.dispatch();
                        var outcome = request.result().join();
                        result = new ContentExecutionResult(outcome.ok(), outcome.error(), Map.of("confirmation",
                                outcome.ok() ? "command_processed_not_refresh_or_playback_end" : "command_unconfirmed"));
                    }
                    var detail = new LinkedHashMap<>(result.detail()); detail.putAll(content.reference());
                    return new ContentExecutionResult(result.ok(), result.error(), detail);
                } finally { SecurityContextHolder.setContext(previous); }
            })).join();
        } catch (java.util.concurrent.CompletionException failed) {
            if (failed.getCause() instanceof RuntimeException cause) throw cause;
            throw failed;
        }
    }

    private static Map<String, Object> integer(int min, int max) { return Map.of("type", "integer", "minimum", min, "maximum", max); }
}
