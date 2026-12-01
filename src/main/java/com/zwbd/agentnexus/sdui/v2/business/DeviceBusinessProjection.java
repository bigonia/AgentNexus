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
        Map<String, BusinessScene> scenes = new LinkedHashMap<>();
        Map<String, BusinessPage> pages = new LinkedHashMap<>();
        String initial = null;
        for (String id : priority) {
            var state = deployments.get(id);
            if (state == null) continue;
            for (BusinessScene scene : state.config().scenes()) {
                if (scenes.putIfAbsent(scene.id(), scene) != null)
                    throw new IllegalArgumentException("duplicate projected scene: " + scene.id());
            }
            for (BusinessPage page : state.config().pages()) {
                if (pages.putIfAbsent(page.pageId(), page) != null)
                    throw new IllegalArgumentException("duplicate projected page: " + page.pageId());
            }
            if (initial == null) initial = state.config().initialPageId();
        }
        return new BusinessConfig(deviceId, 0, List.copyOf(scenes.values()), List.copyOf(pages.values()), initial);
    }

}
