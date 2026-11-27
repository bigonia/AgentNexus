package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.sdui.device.contract.DeviceRuntimePort;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceManagementStore;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import com.zwbd.agentnexus.sdui.device.contract.DeviceForgottenEvent;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTelemetryStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;


@Slf4j
@Service
@RequiredArgsConstructor
public class SduiDeviceService {

    private final ClaimService claimService;
    private final DeviceRuntimePort deviceRuntime;
    private final ApplicationEventPublisher events;
    private final DeviceManagementStore devices;
    private final DeviceTelemetryStore telemetryRepository;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    // ── Update ──

    public DeviceProfile updateDevice(String deviceId, String name, String notes) {
        return devices.updateOwned(currentUserId(), deviceId, name, notes);
    }

    // ── Claim / delete ──

    public DeviceProfile claimByCode(String claimCode, String deviceName) {
        DeviceProfile claimed = claimService.claimByCode(claimCode, deviceName, currentUserId());
        deviceRuntime.onClaimed(claimed.deviceId());
        return claimed;
    }

    @Transactional
    public void deleteDevice(String deviceId) {
        // 撤销设备令牌并清理平台持有的业务、主视图和最近屏幕归属，再解除设备认领。
        telemetryRepository.deleteForDevice(deviceId);
        devices.forgetOwned(currentUserId(), deviceId);
        jdbc.update("DELETE FROM sdui_device_claim_receipt WHERE device_id=?", deviceId);
        events.publishEvent(new DeviceForgottenEvent(deviceId));

        log.info("Device {} deleted from user {}, ownership removed", deviceId, currentUserId());
    }

    // ── Internal ──

    private String currentUserId() {
        String userId = GlobalContext.getUserId();
        if (userId == null || userId.isBlank()) {
            throw new IllegalStateException("user_id is required");
        }
        return userId;
    }

}
