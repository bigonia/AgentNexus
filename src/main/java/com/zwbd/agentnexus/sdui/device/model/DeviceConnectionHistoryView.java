package com.zwbd.agentnexus.sdui.device.model;

import java.util.List;
import java.util.Map;

/** Application query result for the connection history of an owned device. */
public record DeviceConnectionHistoryView(String deviceId,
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
