package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.device.model.DeviceDetailView;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetrySummary;
import com.zwbd.agentnexus.sdui.dto.SduiDeviceDetailResponse;

final class SduiDeviceDetailResponseMapper {

    private SduiDeviceDetailResponseMapper() { }

    static SduiDeviceDetailResponse from(DeviceDetailView view) {
        DeviceTelemetrySummary t = view.lastTelemetry();
        com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary summary = t == null ? null
                : new com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary(
                        t.wifi() == null ? null : new com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary.Wifi(t.wifi().rssi(), t.wifi().ip()),
                        t.memory() == null ? null : new com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary.Memory(
                                t.memory().freeHeapInternal(), t.memory().largestHeapInternal(), t.memory().freeHeapDma(),
                                t.memory().largestHeapDma(), t.memory().freeHeapPsram(), t.memory().largestHeapPsram(),
                                t.memory().freeHeapTotal(), t.memory().fragInternalPct(), t.memory().fragDmaPct(), t.memory().fragPsramPct()),
                        t.temperature() == null ? null : new com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary.Temperature(t.temperature().celsius()),
                        t.power() == null ? null : new com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary.Power(
                                t.power().supported(), t.power().batteryMv(), t.power().batteryPct(), t.power().charging(),
                                t.power().extPowerPresent(), t.power().extPowerCtrl(), t.power().extPowerOn()),
                        t.uptimeS(), t.lastHeartbeatAt());
        return SduiDeviceDetailResponse.builder().deviceId(view.deviceId()).name(view.name()).notes(view.notes())
                .status(view.status()).registrationStatus(view.registrationStatus()).board(view.board())
                .protocolVersion(view.protocolVersion()).schemaVersion(view.schemaVersion())
                .capabilityHash(view.capabilityHash()).capabilitySyncState(view.capabilitySyncState())
                .businessAllowed(view.businessAllowed()).capabilitySummary(view.capabilitySummary()).surface(view.surface())
                .connectedAt(view.connectedAt()).sessionId(view.sessionId()).connectionCount(view.connectionCount())
                .totalUptimeS(view.totalUptimeS()).lastSeenAt(view.lastSeenAt()).claimedAt(view.claimedAt())
                .createdAt(view.createdAt()).lastTelemetry(summary).build();
    }
}
