package com.zwbd.agentnexus.sdui.device.contract;

/** Device-management actions delegated to the active terminal runtime. */
public interface DeviceRuntimePort {
    void onClaimed(String deviceId);
}
