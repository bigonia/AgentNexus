package com.zwbd.agentnexus.sdui.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryPage;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryView;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class DeviceTelemetryResponseMapperTest {

    @Test
    void mapsSampleAndPaginationMetadataToPublicResponse() {
        var sample = new DeviceTelemetryView(7L, "device-1", -42, "10.0.0.1", 21.5,
                100, 90, 80, 70, 60, 50, 40, 10, 20, 30, 120,
                true, 4000, 80, false, true, true, false,
                LocalDateTime.parse("2026-09-25T10:00:00"));
        var page = new DeviceTelemetryPage(List.of(sample), 1, 10, 11, 2, false, true, false);

        var response = DeviceTelemetryResponseMapper.from(page);
        var json = new ObjectMapper().findAndRegisterModules().valueToTree(response);

        assertEquals(-42, json.at("/content/0/wifiRssi").asInt());
        assertEquals("10.0.0.1", json.at("/content/0/ip").asText());
        assertEquals(1, json.get("page").asInt());
        assertEquals(11, json.get("totalElements").asInt());
        assertFalse(json.at("/content/0").has("userId"));
    }
}
