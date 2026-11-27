package com.zwbd.agentnexus.security;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceForgottenEvent;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import com.zwbd.agentnexus.sdui.device.persistence.DeviceProfileMapper;
import com.zwbd.agentnexus.sdui.device.persistence.SduiDeviceRepository;
import com.zwbd.agentnexus.sdui.device.service.SduiDeviceService;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenStore;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Transfers device ownership without granting access to the previous owner's private resources. */
@Service
@RequiredArgsConstructor
public class AdminWorkspaceService {
    private final PlatformUserService users;
    private final SduiDeviceRepository devices;
    private final SduiDeviceService management;
    private final InteractionTokenStore interactionTokens;
    private final JdbcTemplate jdbc;
    private final ApplicationEventPublisher events;

    public DeviceProfile claim(String code, String name) {
        String owner = users.administratorWorkspace().id();
        String previous = GlobalContext.getUserId();
        GlobalContext.set(GlobalContext.KEY_USER_ID, owner);
        try { return management.claimByCode(code, name); }
        finally { GlobalContext.set(GlobalContext.KEY_USER_ID, previous); }
    }

    public record AssignmentResult(DeviceProfile device, boolean reconnectRequired, boolean physicalCleanupConfirmed) { }

    @Transactional
    public AssignmentResult assign(String deviceId, String targetUserId) {
        String target = targetUserId == null || targetUserId.isBlank() ? users.administratorWorkspace().id() : targetUserId;
        users.requireEnabledForUpdate(target);
        var device = devices.findByIdForUpdate(deviceId)
                .orElseThrow(() -> new IllegalArgumentException("设备尚未认领，请先凭绑定码认领"));
        if (target.equals(device.getOwnerUserId())) return new AssignmentResult(DeviceProfileMapper.from(device), false, false);
        interactionTokens.revokeAllOfDevice(deviceId);
        jdbc.update("DELETE FROM sdui_device_claim_receipt WHERE device_id=?", deviceId);
        jdbc.update("DELETE FROM sdui_device_telemetry WHERE device_id=?", deviceId);
        jdbc.update("DELETE FROM sdui_device_connection_log WHERE device_id=?", deviceId);
        jdbc.update("DELETE FROM sdui_device_storage WHERE device_id=?", deviceId);
        device.setOwnerUserId(target);
        device.setClaimedAt(java.time.LocalDateTime.now());
        device.setStatus("OFFLINE");
        device.setSessionId(null);
        device.setConnectedAt(null);
        device.setNotes(null);
        device.setConnectionCount(0);
        device.setTotalUptimeS(0L);
        var result = DeviceProfileMapper.from(devices.saveAndFlush(device));
        events.publishEvent(new DeviceForgottenEvent(deviceId));
        return new AssignmentResult(result, true, false);
    }
}
