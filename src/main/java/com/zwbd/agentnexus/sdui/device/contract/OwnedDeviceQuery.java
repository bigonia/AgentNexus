package com.zwbd.agentnexus.sdui.device.contract;

import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;

import java.util.List;
import java.util.Optional;

/** Tenant-scoped, read-only device directory used by device query use cases. */
public interface OwnedDeviceQuery {

    List<DeviceProfile> listOwned();

    /** Discover devices without an owner that are available to claim. */
    List<DeviceProfile> listUnclaimed();

    Optional<DeviceProfile> findOwned(String deviceId);
}
