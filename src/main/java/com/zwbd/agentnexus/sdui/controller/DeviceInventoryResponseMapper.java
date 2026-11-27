package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.device.model.DeviceInventoryView;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetrySummary;
import com.zwbd.agentnexus.sdui.dto.DeviceInventoryItem;
import com.zwbd.agentnexus.sdui.dto.DeviceInventoryResponse;

final class DeviceInventoryResponseMapper {
    private DeviceInventoryResponseMapper() { }

    static DeviceInventoryResponse from(DeviceInventoryView view) {
        return new DeviceInventoryResponse(view.totalCount(), view.onlineCount(), view.offlineCount(),
                view.page(), view.size(), view.items().stream().map(item -> new DeviceInventoryItem(
                        item.deviceId(), item.name(), item.status(), item.registrationStatus(), item.board(),
                        item.capabilitySyncState(), item.lastSeenAt(), item.connectedAt(), item.connectionCount(),
                        item.claimedAt(), item.createdAt(), summary(item.lastTelemetry()))).toList());
    }

    private static com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary summary(DeviceTelemetrySummary t) {
        if (t == null) return null;
        return new com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary(
                t.wifi() == null ? null : new com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary.Wifi(
                        t.wifi().rssi(), t.wifi().ip()),
                t.memory() == null ? null : new com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary.Memory(
                        t.memory().freeHeapInternal(), t.memory().largestHeapInternal(), t.memory().freeHeapDma(),
                        t.memory().largestHeapDma(), t.memory().freeHeapPsram(), t.memory().largestHeapPsram(),
                        t.memory().freeHeapTotal(), t.memory().fragInternalPct(), t.memory().fragDmaPct(),
                        t.memory().fragPsramPct()),
                t.temperature() == null ? null : new com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary.Temperature(
                        t.temperature().celsius()),
                t.power() == null ? null : new com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary.Power(
                        t.power().supported(), t.power().batteryMv(), t.power().batteryPct(), t.power().charging(),
                        t.power().extPowerPresent(), t.power().extPowerCtrl(), t.power().extPowerOn()),
                t.uptimeS(), t.lastHeartbeatAt());
    }
}
