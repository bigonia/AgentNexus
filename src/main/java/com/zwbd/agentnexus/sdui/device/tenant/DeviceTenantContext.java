package com.zwbd.agentnexus.sdui.device.tenant;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceOwnershipQuery;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import org.springframework.stereotype.Component;

import java.util.function.Supplier;

/** Establishes the owning tenant for work initiated by a device connection. */
@Component
public class DeviceTenantContext implements DeviceTenantScope {

    private final DeviceOwnershipQuery deviceOwnership;

    public DeviceTenantContext(DeviceOwnershipQuery deviceOwnership) {
        this.deviceOwnership = deviceOwnership;
    }

    /** Device owner; returns {@code default} for an unknown or unclaimed device. */
    public String ownerOf(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return GlobalContext.DEFAULT_USER_ID;
        }
        return deviceOwnership.findOwnership(deviceId)
                .map(DeviceOwnershipQuery.DeviceOwnership::ownerUserId)
                .filter(owner -> owner != null && !owner.isBlank())
                .orElse(GlobalContext.DEFAULT_USER_ID);
    }

    /** Run and return a value under the device owner's tenant. */
    public <T> T callWith(String deviceId, Supplier<T> action) {
        String previous = GlobalContext.getString(GlobalContext.KEY_USER_ID);
        GlobalContext.set(GlobalContext.KEY_USER_ID, ownerOf(deviceId));
        try {
            return action.get();
        } finally {
            restore(previous);
        }
    }

    /** Run under the device owner's tenant. */
    public void runWith(String deviceId, Runnable action) {
        callWith(deviceId, () -> {
            action.run();
            return null;
        });
    }

    private static void restore(String previous) {
        if (previous == null || previous.isBlank()) {
            GlobalContext.clear();
        } else {
            GlobalContext.set(GlobalContext.KEY_USER_ID, previous);
        }
    }
}
