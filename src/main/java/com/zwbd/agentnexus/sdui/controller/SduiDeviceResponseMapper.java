package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import com.zwbd.agentnexus.sdui.dto.SduiDeviceResponse;

/** Maps the device application profile to the management API response contract. */
final class SduiDeviceResponseMapper {

    private SduiDeviceResponseMapper() { }

    static SduiDeviceResponse from(DeviceProfile profile) {
        return SduiDeviceResponse.builder()
                .deviceId(profile.deviceId())
                .name(profile.name())
                .status(profile.status())
                .registrationStatus(profile.registrationStatus())
                .notes(profile.notes())
                .connectedAt(profile.connectedAt())
                .sessionId(profile.sessionId())
                .connectionCount(profile.connectionCount())
                .totalUptimeS(profile.totalUptimeS())
                .lastSeenAt(profile.lastSeenAt())
                .claimedAt(profile.claimedAt())
                .createdAt(profile.createdAt())
                .build();
    }
}
