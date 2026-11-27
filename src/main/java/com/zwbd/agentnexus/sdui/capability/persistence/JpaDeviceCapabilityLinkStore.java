package com.zwbd.agentnexus.sdui.capability.persistence;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilityLinkPort;
import com.zwbd.agentnexus.sdui.device.contract.DeviceOwnershipQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 设备 ↔ 能力 Schema 关联的 JPA 实现（增量 1，2026-09-30）。
 *
 * <p>写入是幂等覆盖：设备重新握手可能声明新的 hash，同一个 {@code (deviceId, kind)} 只保留最新的一条。
 * 不清理旧行之外的历史——本期不需要"换过几版能力"的审计，需要时再单独建表，
 * 不把本表做成事件流。</p>
 */
@Component
@RequiredArgsConstructor
public class JpaDeviceCapabilityLinkStore implements DeviceCapabilityLinkPort {

    private final SduiDeviceCapabilityLinkRepository links;
    private final DeviceOwnershipQuery ownership;

    @Override
    @Transactional
    public void link(String deviceId, String kind, String hash) {
        if (isBlank(deviceId) || isBlank(kind) || isBlank(hash)) {
            return;
        }
        if (ownership.findOwnership(deviceId).map(owner -> owner.ownerUserId() == null
                || owner.ownerUserId().isBlank()).orElse(true)) return;
        SduiDeviceCapabilityLink entity = links
                .findById(new SduiDeviceCapabilityLink.Key(deviceId, kind))
                .orElseGet(SduiDeviceCapabilityLink::new);
        entity.setDeviceId(deviceId);
        entity.setKind(kind);
        entity.setHash(hash);
        entity.setLinkedAt(LocalDateTime.now());
        links.save(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public Map<String, String> hashesOf(String deviceId) {
        if (isBlank(deviceId)) {
            return Map.of();
        }
        Map<String, String> hashes = new LinkedHashMap<>();
        for (SduiDeviceCapabilityLink link : links.findByDeviceId(deviceId)) {
            hashes.put(link.getKind(), link.getHash());
        }
        return hashes;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
