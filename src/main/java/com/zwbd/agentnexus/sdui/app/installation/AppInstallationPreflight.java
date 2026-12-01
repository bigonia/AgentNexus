package com.zwbd.agentnexus.sdui.app.installation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentMaterialPreparationService;
import com.zwbd.agentnexus.sdui.orchestration.catalog.CapabilityPackaging;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.V2CapabilityProjection;
import com.zwbd.agentnexus.sdui.v2.display.CustomPageValidator;
import com.zwbd.agentnexus.sdui.workflow.WorkflowV2Actions;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

/** Shared capability and fixed-resource preparation, performed before taking a device command lane. */
@Service
@RequiredArgsConstructor
public class AppInstallationPreflight {
    private final CapabilityQueryService capabilities;
    private final WorkflowV2Actions actions;
    private final AgentMaterialPreparationService preparation;
    private final ResourceCatalogService materials;
    private final CustomPageValidator custom;
    private final ObjectMapper mapper;

    public void prepare(String device, String role, JsonNode definition, Runnable checkpoint) {
        checkpoint.run();
        var schema = capabilities.schemaOf(device).orElseThrow(() -> new IllegalArgumentException("设备能力尚未同步"));
        var packaged = V2CapabilityProjection.from(schema);
        for (JsonNode view : definition.path("views")) {
            if (!role.equals(view.path("role").asText())) continue;
            String type = view.path("sectionType").asText();
            if (custom.custom(type) && !custom.template(device, type).available())
                throw new IllegalArgumentException("Lua页面尚未激活：" + type);
        }
        Set<String> prepared = new HashSet<>();
        walk(definition.path("operations"), step -> {
            if (!step.path("type").asText().equals("call") || !role.equals(step.path("role").asText())) return;
            checkpoint.run();
            String call = step.path("call").asText();
            var spec = actions.specs().get(call);
            if (spec == null || !spec.device()) return;
            if (!CapabilityPackaging.supports(packaged, spec.capability()) && schema.action(spec.capability()) == null)
                throw new IllegalArgumentException("设备不支持动作：" + call);
            if (Set.of("audio.replace_material", "audio.toggle_material").contains(call) && schema.action("audio.resource.stop") == null)
                throw new IllegalArgumentException("切歌要求audio.resource.stop");
            JsonNode arguments = literals(step.path("with"));
            if (WorkflowV2Actions.creationAction(call)) {
                Map<String, Object> fixed = new LinkedHashMap<>();
                for (String key : List.of("creationId", "brightness", "repeat")) {
                    JsonNode value = arguments.get(key);
                    if (value != null && value.isValueNode()) fixed.put(key, mapper.convertValue(value, Object.class));
                }
                actions.preflightCreation(device, call, fixed);
            }
            JsonNode resource = arguments.path("resourceId");
            if (resource.isTextual()) {
                var material = materials.find(resource.asText()).orElseThrow(() -> new IllegalArgumentException("素材不存在或不属于当前用户"));
                if (call.startsWith("audio.") && !"pcm_s16le".equals(material.resource().type())) throw new IllegalArgumentException("音频动作需要PCM素材");
                if (call.equals("image.material") && !SdrResourceCodec.isImage(material.resource().type())) throw new IllegalArgumentException("图片动作需要图片素材");
                if (prepared.add(resource.asText())) preparation.prepare(device, resource.asText(), checkpoint);
            }
        });
        checkpoint.run();
    }

    private JsonNode literals(JsonNode value) {
        if (value.isObject() && value.size() == 1 && value.has("literal")) return value.path("literal");
        if (value.isObject()) {
            var result = mapper.createObjectNode(); value.fields().forEachRemaining(e -> result.set(e.getKey(), literals(e.getValue()))); return result;
        }
        return value;
    }

    private void walk(JsonNode value, java.util.function.Consumer<JsonNode> action) {
        if (value.isObject() && value.has("type") && value.has("id")) action.accept(value);
        if (value.isContainerNode()) value.forEach(child -> walk(child, action));
    }
}
