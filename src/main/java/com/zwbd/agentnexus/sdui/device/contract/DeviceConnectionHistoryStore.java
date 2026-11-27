package com.zwbd.agentnexus.sdui.device.contract;

import java.util.List;
import java.util.Map;

/** Persistence query for device connection history and aggregate counts. */
public interface DeviceConnectionHistoryStore {
    HistoryData fetch(String deviceId, int page, int size);

    record Event(String eventType, String sessionId, String ipAddress,
                 String disconnectReason, String eventAt) { }

    record HistoryData(List<Event> events, int totalConnections, int totalDisconnections,
                       Map<String, Long> disconnectReasons, int totalEvents, int page, int size) { }
}
