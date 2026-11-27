package com.zwbd.agentnexus.sdui.orchestration.contract;

import java.time.LocalDateTime;
import java.util.Optional;

/** Current business ownership of the primary view shown by a device. */
public interface ScreenOwnership {

    record Ownership(String businessId, String deploymentId,
                     String flowKey, String triggerSource, LocalDateTime triggeredAt) { }

    Optional<Ownership> find(String deviceId);

    void assign(String deviceId, Ownership ownership);

    void clear(String deviceId);
}
