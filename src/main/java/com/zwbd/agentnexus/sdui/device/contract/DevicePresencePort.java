package com.zwbd.agentnexus.sdui.device.contract;

import java.util.Optional;

/** Owned-device presence and in-memory discovery operations used by active connections. */
public interface DevicePresencePort {
    int markAllOffline();
    void markConnected(String deviceId, String sessionId, String ipAddress);
    Optional<String> ensureClaimCodeIfUnclaimed(String deviceId);
    void markDisconnected(String deviceId, String sessionId, String disconnectReason);
}
