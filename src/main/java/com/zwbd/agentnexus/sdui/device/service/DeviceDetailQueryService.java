package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.sdui.device.contract.DeviceRuntimeViewPort;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import com.zwbd.agentnexus.sdui.device.model.DeviceDetailView;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetrySummary;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.time.Duration;
import java.time.LocalDateTime;

/** Builds the tenant-scoped device detail view from device, telemetry, and live v2 projections. */
@Service
@RequiredArgsConstructor
public class DeviceDetailQueryService {

    private final OwnedDeviceQuery devices;
    private final DeviceTelemetryQueryService telemetry;
    private final DeviceRuntimeViewPort runtimeViews;

    public Optional<DeviceDetailView> query(String deviceId) {
        Optional<DeviceProfile> device = devices.findOwned(deviceId);
        if (device.isEmpty()) {
            return Optional.empty();
        }

        DeviceProfile d = device.get();
        DeviceRuntimeViewPort.RuntimeView capability = runtimeViews.viewOf(deviceId);
        var latest = telemetry.latest(deviceId);

        return Optional.of(new DeviceDetailView(d.deviceId(), d.name(), d.notes(),
                capability.online() ? "ONLINE" : "OFFLINE", d.registrationStatus(),
                capability.board().orElse(null), capability.protocolVersion(), capability.schemaVersion(),
                capability.capabilityHash(), capability.capabilitySyncState(), capability.businessAllowed(),
                capability.capabilitySummary(), capability.surface(), d.connectedAt(), d.sessionId(),
                d.connectionCount(), totalUptimeSeconds(d.totalUptimeS(), d.connectedAt(), capability.online()),
                d.lastSeenAt(), d.claimedAt(), d.createdAt(),
                summary(latest)));
    }

    private static long totalUptimeSeconds(Long persistedSeconds, LocalDateTime connectedAt, boolean online) {
        long total = persistedSeconds == null ? 0 : Math.max(0, persistedSeconds);
        if (online && connectedAt != null) {
            long currentSession = Duration.between(connectedAt, LocalDateTime.now()).getSeconds();
            if (currentSession > 0) total = Math.addExact(total, currentSession);
        }
        return total;
    }

    private static DeviceTelemetrySummary summary(com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryView telemetry) {
        if (telemetry == null) return null;
        return new DeviceTelemetrySummary(
                new DeviceTelemetrySummary.Wifi(telemetry.wifiRssi(), telemetry.ip()),
                new DeviceTelemetrySummary.Memory(telemetry.freeHeapInternal(), telemetry.largestHeapInternal(),
                        telemetry.freeHeapDma(), telemetry.largestHeapDma(),
                        telemetry.freeHeapPsram(), telemetry.largestHeapPsram(),
                        telemetry.freeHeapTotal(), telemetry.fragInternalPct(),
                        telemetry.fragDmaPct(), telemetry.fragPsramPct()),
                new DeviceTelemetrySummary.Temperature(telemetry.temperature()),
                new DeviceTelemetrySummary.Power(telemetry.powerSupported(), telemetry.batteryMv(),
                        telemetry.batteryPct(), telemetry.charging(), telemetry.extPowerPresent(),
                        telemetry.extPowerCtrl(), telemetry.extPowerOn()),
                telemetry.uptimeS(), telemetry.createdAt() == null ? null : telemetry.createdAt().toString());
    }
}
