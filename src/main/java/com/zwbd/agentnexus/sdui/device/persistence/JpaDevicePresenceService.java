package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.sdui.device.contract.DevicePresencePort;
import com.zwbd.agentnexus.sdui.device.service.UnclaimedDeviceRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

/** Device-domain implementation of owned-device presence and live unclaimed connections. */
@Slf4j
@Repository
@RequiredArgsConstructor
public class JpaDevicePresenceService implements DevicePresencePort {

    private final SduiDeviceRepository devices;
    private final DeviceConnectionLogRepository connectionLogs;
    private final UnclaimedDeviceRegistry unclaimed;

    @Override
    @Transactional
    public int markAllOffline() {
        LocalDateTime now = LocalDateTime.now();
        int updated = 0;
        for (SduiDeviceRepository.ConnectionStateProjection state : devices.onlineConnectionStates()) {
            if (devices.markDisconnectedAfterRestart(state.getDeviceId(), state.getSessionId(), now) == 1) {
                connectionLogs.insertForDevice(state.getDeviceId(), "DISCONNECTED", state.getSessionId(),
                        null, "server_restart", now);
                updated++;
            }
        }
        return updated;
    }

    @Override
    @Transactional
    public void markConnected(String deviceId, String sessionId, String ipAddress) {
        synchronized (unclaimed) {
            SduiDevice device = devices.findByIdForUpdate(deviceId).orElse(null);
            if (device == null || device.getOwnerUserId() == null || device.getOwnerUserId().isBlank()) {
                unclaimed.connected(deviceId, sessionId);
                return;
            }
            LocalDateTime now = LocalDateTime.now();
            boolean newSession = !"ONLINE".equalsIgnoreCase(device.getStatus())
                    || !sessionId.equals(device.getSessionId());
            if (!newSession) return;
            if ("ONLINE".equalsIgnoreCase(device.getStatus()) && device.getSessionId() != null) {
                connectionLogs.insertForDevice(deviceId, "DISCONNECTED", device.getSessionId(), null,
                        "duplicate_login", now);
            }
            device.setStatus("ONLINE");
            device.setConnectedAt(now);
            device.setLastSeenAt(now);
            device.setSessionId(sessionId);
            device.setConnectionCount((device.getConnectionCount() == null ? 0 : device.getConnectionCount()) + 1);
            devices.saveAndFlush(device);
            connectionLogs.insertForDevice(deviceId, "CONNECTED", sessionId, ipAddress, null, now);
        }
    }

    @Override
    @Transactional
    public Optional<String> ensureClaimCodeIfUnclaimed(String deviceId) {
        return unclaimed.claimCode(deviceId);
    }

    @Override
    @Transactional
    public void markDisconnected(String deviceId, String sessionId, String disconnectReason) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        unclaimed.disconnected(deviceId, sessionId);
        int updated = devices.markDisconnectedIfCurrent(deviceId, sessionId, LocalDateTime.now());
        if (updated == 1) {
            connectionLogs.insertForDevice(deviceId, "DISCONNECTED", sessionId, null,
                    disconnectReason == null || disconnectReason.isBlank() ? "session_closed" : disconnectReason,
                    LocalDateTime.now());
            log.info("v2 设备已标记离线: device={}, session={}", deviceId, sessionId);
        } else {
            log.debug("忽略非当前会话的断开事件: device={}, session={}", deviceId, sessionId);
        }
    }

}
