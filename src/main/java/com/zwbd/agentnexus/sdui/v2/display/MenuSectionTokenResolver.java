package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Resolves editor menu action references using the tokens of the applied deployment. */
@Component
@RequiredArgsConstructor
public class MenuSectionTokenResolver {
    private final BusinessConfigService businesses;

    public Object resolve(String deviceId, Object section) {
        return resolve(deviceId, section, null);
    }

    public Object resolve(String deviceId, Object section, String sceneId) {
        if (!(section instanceof Map<?, ?> source)
                || !"menu_section".equals(source.get("sectionType"))
                || !(source.get("fields") instanceof Map<?, ?> fields)
                || !(fields.get("items") instanceof List<?> items)) return section;
        var state = sceneId == null ? businesses.effectiveState(deviceId) : businesses.stateForScene(deviceId, sceneId);
        List<Map<String, Object>> resolved = new ArrayList<>();
        for (Object raw : items) {
            if (!(raw instanceof Map<?, ?> item) || !(item.get("token") instanceof String reference)
                    || reference.isBlank()) {
                throw new IllegalArgumentException("菜单项必须提供非空 token");
            }
            if (!reference.startsWith("@")) {
                Map<String, Object> nextItem = new LinkedHashMap<>();
                item.forEach((key, value) -> nextItem.put(String.valueOf(key), value));
                resolved.add(nextItem);
                continue;
            }
            String flowKey = reference.substring(1);
            String localId = com.zwbd.agentnexus.sdui.orchestration.plan.SceneIdentity.menuId(flowKey);
            boolean local = state.stream().flatMap(active -> active.config().triggers().stream())
                    .anyMatch(binding -> binding.source() == com.zwbd.agentnexus.sdui.v2.business.TriggerSource.MENU
                            && ("menu.select." + localId).equals(binding.triggerId()));
            String token = local ? "local:" + localId : state.stream()
                    .flatMap(active -> active.config().scenes().stream())
                    .filter(scene -> flowKey.equals(scene.name()))
                    .flatMap(scene -> scene.bindings().stream())
                    .flatMap(binding -> binding.responses().stream())
                    .filter(step -> V2Names.ACTION_PLATFORM_REPORT.equals(step.action()))
                    .map(step -> step.params().get("token"))
                    .filter(String.class::isInstance).map(String.class::cast)
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("菜单动作未在设备上部署: " + flowKey));
            Map<String, Object> nextItem = new LinkedHashMap<>();
            item.forEach((key, value) -> nextItem.put(String.valueOf(key), value));
            nextItem.put("token", token);
            resolved.add(nextItem);
        }
        Map<String, Object> nextFields = new LinkedHashMap<>();
        fields.forEach((key, value) -> nextFields.put(String.valueOf(key), value));
        nextFields.put("items", resolved);
        Map<String, Object> nextSection = new LinkedHashMap<>();
        source.forEach((key, value) -> nextSection.put(String.valueOf(key), value));
        nextSection.put("fields", nextFields);
        return nextSection;
    }
}
