package com.zwbd.agentnexus.sdui.device.contract;

import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;


/** Persistence boundary for tenant-owned device management and atomic claiming. */
public interface DeviceManagementStore {
    DeviceProfile updateOwned(String userId, String deviceId, String name, String notes);
    void forgetOwned(String userId, String deviceId);
    DeviceProfile createClaimed(DeviceProfile onlineDevice, String userId, String deviceName);
}
