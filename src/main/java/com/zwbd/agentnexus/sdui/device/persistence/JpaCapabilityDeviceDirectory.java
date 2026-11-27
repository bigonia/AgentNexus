package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilityDeviceDirectory;
import lombok.RequiredArgsConstructor;
import com.zwbd.agentnexus.security.PlatformAccess;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/** Persistence adapter for the tenant-scoped capability device directory port. */
@Service
@RequiredArgsConstructor
public class JpaCapabilityDeviceDirectory implements CapabilityDeviceDirectory {

    private final SduiDeviceRepository devices;

    @Override
    public List<DeviceSummary> findOwnedBy(String ownerUserId) {
        return (PlatformAccess.isAdmin() ? devices.findAll() : devices.findByOwnerUserId(ownerUserId)).stream()
                .map(device -> new DeviceSummary(device.getDeviceId()))
                .toList();
    }

    @Override
    public Optional<DeviceSummary> findOwned(String ownerUserId, String deviceId) {
        return devices.findById(deviceId)
                .filter(device -> PlatformAccess.isAdmin() || ownerUserId != null && ownerUserId.equals(device.getOwnerUserId()))
                .map(device -> new DeviceSummary(device.getDeviceId()));
    }
}
