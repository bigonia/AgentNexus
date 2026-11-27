package com.zwbd.agentnexus.sdui.capability.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

/** 设备 ↔ 能力 Schema 关联仓库，主键是 {@code (device_id, kind)}。 */
public interface SduiDeviceCapabilityLinkRepository
        extends JpaRepository<SduiDeviceCapabilityLink, SduiDeviceCapabilityLink.Key> {

    List<SduiDeviceCapabilityLink> findByDeviceId(String deviceId);
}
