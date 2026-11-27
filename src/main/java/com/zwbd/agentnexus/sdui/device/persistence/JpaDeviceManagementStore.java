package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.sdui.device.contract.DeviceManagementStore;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

@Repository
@RequiredArgsConstructor
public class JpaDeviceManagementStore implements DeviceManagementStore {

    private final SduiDeviceRepository devices;

    @Override
    @Transactional
    public DeviceProfile updateOwned(String userId, String deviceId, String name, String notes) {
        SduiDevice device = ownedForUpdate(userId, deviceId);
        if (name != null && !name.isBlank()) device.setName(name.trim());
        if (notes != null) device.setNotes(notes.isBlank() ? null : notes.trim());
        return DeviceProfileMapper.from(devices.save(device));
    }

    @Override
    @Transactional
    public void forgetOwned(String userId, String deviceId) {
        SduiDevice device = ownedForUpdate(userId, deviceId);
        devices.delete(device);
        devices.flush();
    }

    @Override
    @Transactional
    public DeviceProfile createClaimed(DeviceProfile onlineDevice, String userId, String deviceName) {
        if (devices.existsById(onlineDevice.deviceId())) {
            throw new IllegalArgumentException("device already claimed");
        }
        SduiDevice device = new SduiDevice();
        device.setDeviceId(onlineDevice.deviceId());
        device.setOwnerUserId(userId);
        device.setName(deviceName == null || deviceName.isBlank() ? onlineDevice.name() : deviceName.trim());
        device.setStatus("ONLINE");
        device.setRegistrationStatus("CLAIMED");
        device.setSessionId(onlineDevice.sessionId());
        device.setConnectedAt(onlineDevice.connectedAt());
        device.setLastSeenAt(LocalDateTime.now());
        device.setClaimedAt(LocalDateTime.now());
        device.setConnectionCount(1);
        return DeviceProfileMapper.from(devices.saveAndFlush(device));
    }

    private SduiDevice ownedForUpdate(String userId, String deviceId) {
        return devices.findByIdForUpdate(deviceId)
                .filter(device -> userId.equals(device.getOwnerUserId()))
                .orElseThrow(() -> new IllegalArgumentException("device not found or not owned"));
    }
}
