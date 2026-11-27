package com.zwbd.agentnexus.sdui.device.model;

import java.util.List;

/** Tenant-visible, filtered device inventory application result. */
public record DeviceInventoryView(int totalCount, int onlineCount, int offlineCount,
                                  int page, int size, List<Item> items) {
    public DeviceInventoryView { items = List.copyOf(items); }

    public record Item(String deviceId, String name, String status, String registrationStatus,
                       String board, String capabilitySyncState, String lastSeenAt, String connectedAt,
                       Integer connectionCount, String claimedAt, String createdAt,
                       DeviceTelemetrySummary lastTelemetry) { }
}
