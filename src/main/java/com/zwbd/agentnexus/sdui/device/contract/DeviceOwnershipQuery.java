package com.zwbd.agentnexus.sdui.device.contract;

import java.util.Optional;

/** Read-only device ownership information exposed to other application domains. */
public interface DeviceOwnershipQuery {

    Optional<DeviceOwnership> findOwnership(String deviceId);

    record DeviceOwnership(String ownerUserId) {
        public DeviceOwnership {
            ownerUserId = ownerUserId == null ? "" : ownerUserId;
        }

        public boolean claimed() {
            return !ownerUserId.isBlank();
        }
    }
}
