package com.zwbd.agentnexus.sdui.v2.display;

import java.time.LocalDateTime;
import java.util.Optional;

/** 持久化记录最近触发并拥有设备主屏的业务环节。 */
public interface ScreenOwnershipStore {

    record Ownership(String businessId,
                     String deploymentId,
                     int businessVersion,
                     String flowKey,
                     String triggerSource,
                     LocalDateTime triggeredAt) {
    }

    Optional<Ownership> find(String deviceId);

    void assign(String deviceId, Ownership ownership);

    void clear(String deviceId);
}
