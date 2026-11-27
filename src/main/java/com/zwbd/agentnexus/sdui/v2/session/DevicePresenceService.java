package com.zwbd.agentnexus.sdui.v2.session;

import com.zwbd.agentnexus.sdui.device.contract.DevicePresencePort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

/** v2 connection lifecycle coordinator; persistence and claim-code rules belong to the device domain. */
@Slf4j
@Service
public class DevicePresenceService {

    private final DevicePresencePort presence;
    private final ClaimCodePresenter claimCodePresenter;
    private volatile boolean startupStatusReconciled;

    public DevicePresenceService(DevicePresencePort presence, ClaimCodePresenter claimCodePresenter) {
        this.presence = presence;
        this.claimCodePresenter = claimCodePresenter;
    }

    /** No WebSocket sessions survive a process restart; persisted ONLINE state must not. */
    @EventListener(ApplicationReadyEvent.class)
    public void markAllOfflineAfterPlatformRestart() {
        reconcileStartupStatus();
    }

    public void markConnected(String deviceId, String sessionId, String ipAddress) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        reconcileStartupStatus();
        presence.markConnected(deviceId, sessionId, ipAddress);
    }

    /** Called only after {@code device.ready}; never pushes to a half-initialized terminal. */
    public boolean showClaimCodeIfUnclaimed(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return false;
        }
        String claimCode = presence.ensureClaimCodeIfUnclaimed(deviceId).orElse(null);
        if (claimCode == null) {
            return false;
        }
        try {
            claimCodePresenter.show(deviceId, claimCode);
        } catch (RuntimeException e) {
            log.warn("未认领设备认领码视图下发异常: device={}, error={}", deviceId, e.getMessage());
        }
        return true;
    }

    public void markDisconnected(String deviceId, String sessionId, String disconnectReason) {
        presence.markDisconnected(deviceId, sessionId, disconnectReason);
    }

    private synchronized void reconcileStartupStatus() {
        if (startupStatusReconciled) {
            return;
        }
        int updated = presence.markAllOffline();
        startupStatusReconciled = true;
        if (updated > 0) {
            log.info("平台启动时将 {} 台遗留在线设备标记为离线", updated);
        }
    }
}
