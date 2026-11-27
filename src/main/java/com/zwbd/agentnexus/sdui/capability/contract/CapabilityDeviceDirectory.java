package com.zwbd.agentnexus.sdui.capability.contract;

import java.util.List;
import java.util.Optional;

/** Tenant-scoped device identity query used by capability-management use cases. */
public interface CapabilityDeviceDirectory {
    List<DeviceSummary> findOwnedBy(String ownerUserId);

    Optional<DeviceSummary> findOwned(String ownerUserId, String deviceId);

    record DeviceSummary(String deviceId) { }
}
