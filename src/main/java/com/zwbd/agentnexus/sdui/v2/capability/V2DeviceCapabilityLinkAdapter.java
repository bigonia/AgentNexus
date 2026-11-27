package com.zwbd.agentnexus.sdui.v2.capability;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilityLinkPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/** Maps the v2 {@link SchemaKind} view of device→schema links to the protocol-neutral persistence port. */
@Component
@RequiredArgsConstructor
public class V2DeviceCapabilityLinkAdapter implements DeviceCapabilityLinkStore {

    private final DeviceCapabilityLinkPort links;

    @Override
    public void link(String deviceId, SchemaKind kind, String hash) {
        if (kind != null) {
            links.link(deviceId, kind.wireName(), hash);
        }
    }

    @Override
    public Map<SchemaKind, String> linksOf(String deviceId) {
        Map<String, String> stored = links.hashesOf(deviceId);
        if (stored.isEmpty()) {
            return Map.of();
        }
        Map<SchemaKind, String> result = new EnumMap<>(SchemaKind.class);
        for (Map.Entry<String, String> entry : stored.entrySet()) {
            Optional<SchemaKind> kind = SchemaKind.fromWire(entry.getKey());
            // 认不出的 kind 直接忽略：宁可少一份能力，也不把未知字节当成已知 Schema。
            kind.ifPresent(value -> result.put(value, entry.getValue()));
        }
        return result;
    }
}
