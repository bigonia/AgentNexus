package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;

public final class DeviceProfileMapper {
    private DeviceProfileMapper() { }

    public static DeviceProfile from(SduiDevice device) {
        return new DeviceProfile(device.getDeviceId(), device.getName(), device.getStatus(),
                device.getRegistrationStatus(), device.getNotes(), device.getConnectedAt(), device.getSessionId(),
                device.getConnectionCount(), device.getTotalUptimeS(), device.getLastSeenAt(), device.getClaimedAt(),
                device.getCreatedAt());
    }
}
