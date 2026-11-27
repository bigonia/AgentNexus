package com.zwbd.agentnexus.sdui.v2.capability;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 设备 ↔ 能力 Schema 关联的**内存实现**，只用于测试。
 *
 * <p>它故意留在测试源码里：放进主源码会让人以为"不落库也能离线读能力"，
 * 而增量 1 要的恰恰是**跨重启留存**——那正是内存版做不到的事。</p>
 */
public class InMemoryDeviceCapabilityLinkStore implements DeviceCapabilityLinkStore {

    private final Map<String, Map<SchemaKind, String>> links = new ConcurrentHashMap<>();

    @Override
    public void link(String deviceId, SchemaKind kind, String hash) {
        if (deviceId == null || kind == null || hash == null || hash.isBlank()) {
            return;
        }
        links.computeIfAbsent(deviceId, key -> new ConcurrentHashMap<>()).put(kind, hash);
    }

    @Override
    public Map<SchemaKind, String> linksOf(String deviceId) {
        if (deviceId == null) {
            return Map.of();
        }
        Map<SchemaKind, String> stored = links.get(deviceId);
        return stored == null ? Map.of() : Map.copyOf(stored);
    }
}
