package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.orchestration.contract.PrimaryViewSnapshotPort;

import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Owns the canonical snapshot of the last complete v2 Section published to a device. */
@Component
public class SectionViewResolver {

    private final PrimaryViewSnapshotPort store;

    public SectionViewResolver(PrimaryViewSnapshotPort store) {
        this.store = store;
    }

    /** Store a complete v2 Section and the rule group activated atomically with it. */
    public void remember(String deviceId, Map<String, Object> section, String sceneId) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        if (section == null || section.isEmpty()) {
            store.delete(deviceId);
            return;
        }
        store.save(deviceId, normalize(section), blankToNull(sceneId));
    }

    /** Update the Section snapshot while retaining the currently active rule group. */
    public void remember(String deviceId, Map<String, Object> section) {
        remember(deviceId, section, currentSceneId(deviceId).orElse(null));
    }

    public Optional<PrimaryViewSnapshotPort.Snapshot> snapshot(String deviceId) {
        return deviceId == null ? Optional.empty() : store.find(deviceId);
    }

    public Optional<Map<String, Object>> current(String deviceId) {
        return snapshot(deviceId).map(PrimaryViewSnapshotPort.Snapshot::section);
    }

    public Optional<String> currentSceneId(String deviceId) {
        return snapshot(deviceId).map(PrimaryViewSnapshotPort.Snapshot::sceneId).filter(sceneId -> sceneId != null);
    }

    public void forget(String deviceId) {
        if (deviceId != null) {
            store.delete(deviceId);
        }
    }

    private static Map<String, Object> normalize(Map<String, Object> raw) {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("sectionId", raw.get("sectionId"));
        section.put("sectionType", raw.getOrDefault("sectionType", raw.get("type")));
        if (raw.containsKey("pageId") || raw.containsKey("page_id")) section.put("pageId", raw.getOrDefault("pageId", raw.get("page_id")));
        if (raw.containsKey("backPageId") || raw.containsKey("back_page_id")) section.put("backPageId", raw.getOrDefault("backPageId", raw.get("back_page_id")));
        Object fields = raw.get("fields");
        if (fields instanceof Map<?, ?> map) {
            Map<String, Object> normalizedFields = new LinkedHashMap<>();
            map.forEach((key, value) -> normalizedFields.put(String.valueOf(key), value));
            section.put("fields", normalizedFields);
        } else {
            Map<String, Object> wireFields = new LinkedHashMap<>(raw);
            Set.of("type", "scene_id", "page_id", "back_page_id", "pageId", "backPageId", "sectionId", "sectionType").forEach(wireFields::remove);
            section.put("fields", wireFields);
        }
        return section;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
