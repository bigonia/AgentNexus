package com.zwbd.agentnexus.sdui.orchestration.validate;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Counts nonempty page rule groups and external execution groups, with system navigation reserve. */
public final class SceneBudget {

    public static final int DEVICE_SCENE_LIMIT = 8;

    /** Reserve the home and application-selector rule slots before business admission. */
    public static final int PLATFORM_HOME_SCENES = 2;

    /** 业务页面可用 scene 数：终端上限扣除平台首页占用。 */
    public static int businessSceneLimit() {
        return DEVICE_SCENE_LIMIT - PLATFORM_HOME_SCENES;
    }

    private SceneBudget() {
    }

    /**
     * 每个槽位被哪些**页面**占用一格 scene。
     *
     * @return key 恒为枚举的全部取值（没有占用时为**空列表**，不是一个缺键）——缺键会让调用方
     *         在 {@code getOrDefault} 与 {@code get} 之间反复试探，而"没有占用"本身就是结论
     */
    public static Map<DeviceRole, List<String>> scenePages(BusinessDefinition definition) {
        Map<DeviceRole, List<String>> result = new LinkedHashMap<>();
        result.put(DeviceRole.LOCAL, new ArrayList<>());
        result.put(DeviceRole.TARGET, new ArrayList<>());
        for (var flow : definition.flows()) {
            if (flow.entry() == null || flow.steps().isEmpty()) continue;
            if (flow.entry().isDevice()) {
                definition.ui(flow.entry().ui()).ifPresent(ui -> {
                    if (!result.get(ui.owner()).contains(ui.key())) result.get(ui.owner()).add(ui.key());
                });
            } else if (flow.entry().isExternal()) result.get(DeviceRole.LOCAL).add("external:" + flow.key());
        }
        Map<DeviceRole, List<String>> immutable = new LinkedHashMap<>();
        result.forEach((role, pages) -> immutable.put(role, Collections.unmodifiableList(pages)));
        return immutable;
    }

    /** 某个槽位占用几格。 */
    public static int count(Map<DeviceRole, List<String>> scenePages, DeviceRole role) {
        List<String> pages = scenePages.get(role);
        return pages == null ? 0 : pages.size();
    }
}
