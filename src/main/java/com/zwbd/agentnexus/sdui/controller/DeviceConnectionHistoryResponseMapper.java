package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.device.model.DeviceConnectionHistoryView;
import com.zwbd.agentnexus.sdui.dto.DeviceConnectionHistoryResponse;

final class DeviceConnectionHistoryResponseMapper {
    private DeviceConnectionHistoryResponseMapper() { }

    static DeviceConnectionHistoryResponse from(DeviceConnectionHistoryView view) {
        var current = view.currentSession();
        var stats = view.stats();
        return new DeviceConnectionHistoryResponse(view.deviceId(),
                current == null ? null : new DeviceConnectionHistoryResponse.CurrentSession(
                        current.connectedAt(), current.sessionId(), current.durationS()),
                stats == null ? null : new DeviceConnectionHistoryResponse.Stats(
                        stats.totalConnections(), stats.totalDisconnections(), stats.disconnectReasons()),
                view.events().stream().map(event -> new DeviceConnectionHistoryResponse.Event(
                        event.eventType(), event.sessionId(), event.ipAddress(),
                        event.disconnectReason(), event.eventAt())).toList(),
                view.page(), view.size(), view.totalEvents());
    }
}
