package com.zwbd.agentnexus.sdui.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.device.model.DeviceInventoryView;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetrySummary;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class DeviceInventoryResponseMapperTest {
    @Test
    void mapsInventoryAndNestedTelemetryToPublicApiShape() {
        var telemetry = new DeviceTelemetrySummary(new DeviceTelemetrySummary.Wifi(-43, "10.0.0.2"),
                null, null, null, 120, "2026-09-25T10:00:00");
        var view = new DeviceInventoryView(1, 1, 0, 0, 20,
                List.of(new DeviceInventoryView.Item("device-1", "Kitchen", "ONLINE", "CLAIMED",
                        "LCD085", "SYNCED", null, null, 1, null, null, telemetry)));

        var json = new ObjectMapper().valueToTree(DeviceInventoryResponseMapper.from(view));

        assertEquals("device-1", json.at("/items/0/deviceId").asText());
        assertEquals(-43, json.at("/items/0/lastTelemetry/wifi/rssi").asInt());
        assertEquals(1, json.get("onlineCount").asInt());
    }
}
