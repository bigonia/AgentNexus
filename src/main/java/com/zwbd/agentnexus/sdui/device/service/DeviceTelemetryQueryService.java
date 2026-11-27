package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTelemetryStore;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryPage;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Tenant-scoped telemetry query use cases and persistence-to-API projections. */
@Service
@RequiredArgsConstructor
public class DeviceTelemetryQueryService {

    private final OwnedDeviceQuery devices;
    private final DeviceTelemetryStore telemetry;

    public DeviceTelemetryPage page(String deviceId, int page, int size) {
        requireOwned(deviceId);
        int normalizedPage = Math.max(page, 0);
        int normalizedSize = Math.min(Math.max(size, 1), 200);
        return telemetry.page(deviceId, normalizedPage, normalizedSize);
    }

    public DeviceTelemetryView latest(String deviceId) {
        requireOwned(deviceId);
        return telemetry.latest(deviceId).orElse(null);
    }

    public Map<String, DeviceTelemetryView> latestForOwnedDevices(Collection<String> deviceIds) {
        if (deviceIds == null || deviceIds.isEmpty()) {
            return Map.of();
        }
        Set<String> requestedIds = Set.copyOf(deviceIds);
        List<String> ownedIds = devices.listOwned().stream()
                .map(DeviceProfile::deviceId)
                .filter(requestedIds::contains)
                .toList();
        if (ownedIds.isEmpty()) {
            return Map.of();
        }
        return telemetry.latestForDevices(ownedIds);
    }

    private void requireOwned(String deviceId) {
        devices.findOwned(deviceId)
                .orElseThrow(() -> new IllegalArgumentException("device not found or not owned"));
    }
}
