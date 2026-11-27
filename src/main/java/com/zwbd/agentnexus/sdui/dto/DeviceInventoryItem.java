package com.zwbd.agentnexus.sdui.dto;

/** One tenant-visible device row with its current runtime projection. */
public record DeviceInventoryItem(
        String deviceId,
        String name,
        String status,
        String registrationStatus,
        String board,
        String capabilitySyncState,
        String lastSeenAt,
        String connectedAt,
        Integer connectionCount,
        String claimedAt,
        String createdAt,
        DeviceTelemetrySummary lastTelemetry) {
}
