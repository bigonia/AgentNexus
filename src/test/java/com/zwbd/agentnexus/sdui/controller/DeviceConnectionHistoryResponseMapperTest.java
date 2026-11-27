package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.device.model.DeviceConnectionHistoryView;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DeviceConnectionHistoryResponseMapperTest {

    @Test
    void mapsApplicationHistoryToPublicResponse() {
        var view = new DeviceConnectionHistoryView("device-1",
                new DeviceConnectionHistoryView.CurrentSession("2026-09-25T10:00:00", "session-1", 30L),
                new DeviceConnectionHistoryView.Stats(4, 3, Map.of("network", 2L)),
                List.of(new DeviceConnectionHistoryView.Event("connected", "session-1", "127.0.0.1", null,
                        "2026-09-25T10:00:00")), 1, 10, 7);

        var response = DeviceConnectionHistoryResponseMapper.from(view);

        assertEquals("device-1", response.deviceId());
        assertEquals(30L, response.currentSession().durationS());
        assertEquals(2L, response.stats().disconnectReasons().get("network"));
        assertEquals("connected", response.events().get(0).eventType());
        assertEquals(7, response.totalEvents());
    }
}
