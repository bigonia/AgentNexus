package com.zwbd.agentnexus.sdui.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.device.model.TelemetryTrendView;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TelemetryTrendsResponseMapperTest {
    @Test
    void mapsNestedTrendSeriesToPublicApiShape() {
        var point = new TelemetryTrendView.Point("2026-09-25T10:00:00", 23.1, 20.0, 25.0);
        var view = new TelemetryTrendView("device-1", "24h", "10m", 1,
                Map.of("temperature", Map.of("celsius", List.of(point))));

        var json = new ObjectMapper().valueToTree(TelemetryTrendsResponseMapper.from(view));

        assertEquals("device-1", json.get("deviceId").asText());
        assertEquals(23.1, json.at("/series/temperature/celsius/0/avg").asDouble());
        assertEquals(1, json.get("pointCount").asInt());
    }
}
