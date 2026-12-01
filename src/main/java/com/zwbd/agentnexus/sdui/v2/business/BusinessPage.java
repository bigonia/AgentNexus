package com.zwbd.agentnexus.sdui.v2.business;

import com.zwbd.agentnexus.sdui.orchestration.json.JsonValues;
import java.util.LinkedHashMap;
import java.util.Map;

/** An installed native page. Identity belongs to the directory, not the template body. */
public record BusinessPage(String pageId, String sceneId, String backPageId,
                           Map<String, Object> body, Map<String, String> values, String uiKey) {
    public BusinessPage(String pageId, String sceneId, String backPageId, Map<String, Object> body, Map<String, String> values) {
        this(pageId, sceneId, backPageId, body, values, null);
    }
    public BusinessPage {
        body = JsonValues.immutableObject(body);
        values = values == null ? Map.of() : Map.copyOf(values);
    }

    public Map<String, Object> toWire() {
        Map<String, Object> page = new LinkedHashMap<>();
        page.put("page_id", pageId);
        if (sceneId != null && !sceneId.isBlank()) page.put("scene_id", sceneId);
        if (backPageId != null) page.put("back_page_id", backPageId);
        page.put("body", body);
        if (!values.isEmpty()) page.put("values", values);
        return page;
    }

    public Map<String, Object> toPersisted() {
        Map<String, Object> page = new LinkedHashMap<>(toWire());
        if (uiKey != null) page.put("uiKey", uiKey);
        return page;
    }

    @SuppressWarnings("unchecked")
    public static BusinessPage fromPersisted(Map<String, Object> page) {
        return new BusinessPage((String) page.get("page_id"), (String) page.get("scene_id"),
                (String) page.get("back_page_id"), (Map<String, Object>) page.get("body"),
                (Map<String, String>) page.getOrDefault("values", Map.of()), (String) page.get("uiKey"));
    }
}
