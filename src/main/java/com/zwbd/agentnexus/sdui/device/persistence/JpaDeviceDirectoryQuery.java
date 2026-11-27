package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.security.PlatformAccess;
import com.zwbd.agentnexus.sdui.device.contract.DeviceOwnershipQuery;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import com.zwbd.agentnexus.sdui.device.service.UnclaimedDeviceRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/** JPA adapter for tenant-owned device directory and cross-domain ownership reads. */
@Service
@RequiredArgsConstructor
public class JpaDeviceDirectoryQuery implements OwnedDeviceQuery, DeviceOwnershipQuery {

    private final SduiDeviceRepository devices;
    private final UnclaimedDeviceRegistry unclaimed;

    @Override
    public List<DeviceProfile> listOwned() {
        return (PlatformAccess.isAdmin() ? devices.findAll() : devices.findByOwnerUserId(currentUserId()))
                .stream().map(DeviceProfileMapper::from).toList();
    }

    @Override
    public List<DeviceProfile> listUnclaimed() {
        return PlatformAccess.isAdmin() ? unclaimed.list() : List.of();
    }

    @Override
    public Optional<DeviceProfile> findOwned(String deviceId) {
        String userId = currentUserId();
        return devices.findById(deviceId)
                .filter(device -> PlatformAccess.isAdmin() || userId.equals(device.getOwnerUserId()))
                .map(DeviceProfileMapper::from);
    }

    @Override
    public Optional<DeviceOwnership> findOwnership(String deviceId) {
        return devices.findById(deviceId).map(device -> new DeviceOwnership(device.getOwnerUserId()));
    }

    private static String currentUserId() {
        String userId = GlobalContext.getUserId();
        if (userId == null || userId.isBlank()) {
            throw new IllegalStateException("user_id is required");
        }
        return userId;
    }
}
