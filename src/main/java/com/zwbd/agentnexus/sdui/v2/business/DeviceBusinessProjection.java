package com.zwbd.agentnexus.sdui.v2.business;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Compiles platform deployment order into ordinary terminal scenes, without instance wire commands. */
public final class DeviceBusinessProjection {
    private DeviceBusinessProjection() { }

    public static BusinessConfig compose(String deviceId,
            Map<String, BusinessConfigService.ActiveBusinessState> deployments, List<String> installOrder) {
        List<String> priority = new ArrayList<>(installOrder);
        java.util.Collections.reverse(priority);
        Map<String, TriggerBinding> cascade = new LinkedHashMap<>();
        for (String id : priority) {
            var state = deployments.get(id);
            if (state != null && !id.startsWith("wf2:")) physicalBindings(state.config()).forEach(cascade::putIfAbsent);
        }
        Map<String, BusinessScene> scenes = new LinkedHashMap<>();
        String primary = priority.stream().filter(id -> !id.startsWith("wf2:")).findFirst().orElse(null);
        for (String id : priority) {
            var state = deployments.get(id);
            if (state == null) continue;
            // V2 event bindings are strictly scoped to their declared page, never cascaded.
            if (id.startsWith("wf2:")) {
                for (BusinessScene scene : state.config().scenes()) {
                    if (scenes.putIfAbsent(scene.id(), scene) != null)
                        throw new IllegalArgumentException("duplicate projected scene: " + scene.id());
                }
                continue;
            }
            Map<String, TriggerBinding> routes = id.equals(primary) ? cascade : physicalBindings(state.config());
            for (BusinessScene scene : state.config().scenes()) {
                List<TriggerBinding> bindings = new ArrayList<>();
                scene.bindings().stream().filter(TriggerBinding::isPlatformTrigger).forEach(bindings::add);
                routes.values().stream().filter(binding -> (scene.name() == null || !scene.name().startsWith("menu-ui:"))
                        || !("button.pwr.short_press".equals(binding.triggerId())
                        || "button.plus.short_press".equals(binding.triggerId()))).forEach(bindings::add);
                if (scenes.putIfAbsent(scene.id(), scene.withBindings(bindings)) != null) {
                    throw new IllegalArgumentException("duplicate projected scene: " + scene.id());
                }
            }
        }
        return new BusinessConfig(deviceId, 0, List.copyOf(scenes.values()));
    }

    private static Map<String, TriggerBinding> physicalBindings(BusinessConfig config) {
        Map<String, TriggerBinding> result = new LinkedHashMap<>();
        config.triggers().stream().filter(binding -> !binding.isPlatformTrigger())
                .forEach(binding -> result.putIfAbsent(binding.wireTrigger(), binding));
        return result;
    }
}
