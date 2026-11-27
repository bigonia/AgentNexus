package com.zwbd.agentnexus.sdui.dto;

import java.util.List;
import java.util.Map;

/** Tenant-checked connection history API projection. */
public record DeviceConnectionHistoryResponse(
        String deviceId,
        CurrentSession currentSession,
        Stats stats,
        List<Event> events,
        int page,
        int size,
        int totalEvents) {

    public record CurrentSession(String connectedAt, String sessionId, Long durationS) { }

    public record Stats(int totalConnections, int totalDisconnections, Map<String, Long> disconnectReasons) { }

    public record Event(String eventType, String sessionId, String ipAddress,
                        String disconnectReason, String eventAt) { }
}
