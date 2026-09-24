package com.zwbd.agentnexus.sdui.service;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.model.SduiDevice;
import com.zwbd.agentnexus.sdui.model.SduiDeviceTelemetry;
import com.zwbd.agentnexus.sdui.repo.SduiDeviceRepository;
import com.zwbd.agentnexus.sdui.repo.SduiDeviceTelemetryRepository;
import com.zwbd.agentnexus.sdui.section.SectionPresets;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class SduiDeviceService {

    private final DeviceLifecycleService lifecycleService;
    private final ClaimService claimService;
    private final PrimaryViewPublisher primaryViewPublisher;
    private final BusinessConfigService businessConfigs;
    private final DeviceConnectionRegistry connections;
    private final SduiDeviceRepository deviceRepository;
    private final SduiDeviceTelemetryRepository telemetryRepository;

    // ── Device queries ──

    public long countDevices() { return deviceRepository.countByOwnerUserId(currentUserId()); }
    public long countOnlineDevices() { return deviceRepository.countByOwnerUserIdAndStatusIgnoreCase(currentUserId(), "ONLINE"); }
    public long countOfflineDevices() { return deviceRepository.countByOwnerUserIdAndStatusIgnoreCase(currentUserId(), "OFFLINE"); }

    public List<SduiDevice> listDevices() {
        lifecycleService.refreshOnlineStatus();
        return deviceRepository.findByOwnerUserId(currentUserId());
    }

    public List<SduiDevice> listUnclaimedDevices() {
        return deviceRepository.findByRegistrationStatus("UNCLAIMED");
    }

    public Optional<SduiDevice> getDevice(String deviceId) {
        lifecycleService.refreshOnlineStatus();
        return deviceRepository.findById(deviceId)
                .filter(d -> currentUserId().equals(d.getOwnerUserId()));
    }

    public Page<SduiDeviceTelemetry> getTelemetry(String deviceId, int page, int size) {
        requireOwned(deviceId);
        return telemetryRepository.findByDeviceIdOrderByCreatedAtDesc(deviceId, PageRequest.of(page, size));
    }

    public SduiDeviceTelemetry getLatestTelemetry(String deviceId) {
        return telemetryRepository.findFirstByDeviceIdOrderByCreatedAtDesc(deviceId);
    }

    // ── Update ──

    @Transactional
    public SduiDevice updateDevice(String deviceId, String name, String notes) {
        SduiDevice device = deviceRepository.findById(deviceId)
                .filter(d -> currentUserId().equals(d.getOwnerUserId()))
                .orElseThrow(() -> new IllegalArgumentException("device not found or not owned"));
        if (name != null && !name.isBlank()) {
            device.setName(name.trim());
        }
        if (notes != null) {
            device.setNotes(notes.isBlank() ? null : notes.trim());
        }
        return deviceRepository.save(device);
    }

    // ── Claim / delete ──

    public SduiDevice claimDevice(String deviceId, String claimCode, String deviceName) {
        SduiDevice device = claimService.claimDevice(deviceId, claimCode, deviceName, currentUserId());
        try {
            primaryViewPublisher.publish(deviceId, SectionPresets.claimedSuccessScene());
        } catch (Exception e) {
            log.warn("Failed to push claimed success scene to device {}: {}", deviceId, e.getMessage());
        }
        return device;
    }

    @Transactional
    public void deleteDevice(String deviceId) {
        SduiDevice device = deviceRepository.findById(deviceId)
                .filter(d -> currentUserId().equals(d.getOwnerUserId()))
                .orElseThrow(() -> new IllegalArgumentException("device not found or not owned"));

        // 撤销设备令牌并清理平台持有的业务、主视图和最近屏幕归属，再解除设备认领。
        businessConfigs.forget(deviceId);
        telemetryRepository.deleteByDeviceId(deviceId);
        device.setOwnerUserId("");
        device.setRegistrationStatus("UNCLAIMED");
        device.setClaimCode(null);
        device.setClaimCodeExpireAt(null);
        device.setClaimedAt(null);
        device.setCurrentPageId(null);
        device.setCurrentAppId(null);
        device.setStatus("OFFLINE");

        connections.disconnect(deviceId);

        log.info("Device {} deleted from user {}, reset to unclaimed", deviceId, currentUserId());
    }

    // ── Internal ──

    private void requireOwned(String deviceId) {
        deviceRepository.findById(deviceId)
                .filter(d -> currentUserId().equals(d.getOwnerUserId()))
                .orElseThrow(() -> new IllegalArgumentException("device not found or not owned"));
    }

    public String currentUserId() {
        String userId = GlobalContext.getUserId();
        if (userId == null || userId.isBlank()) {
            throw new IllegalStateException("user_id is required");
        }
        return userId;
    }

}
