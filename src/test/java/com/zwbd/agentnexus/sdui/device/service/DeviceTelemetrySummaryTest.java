package com.zwbd.agentnexus.sdui.device.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.dto.DeviceTelemetrySummary;
import com.zwbd.agentnexus.sdui.dto.SduiDeviceTelemetryResponse;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class DeviceTelemetrySummaryTest {

    @Test
    void typedSummaryRetainsNestedTelemetryWireShapeIncludingNullValues() {
        SduiDeviceTelemetryResponse sample = SduiDeviceTelemetryResponse.builder()
                .wifiRssi(-42)
                .ip("192.0.2.1")
                .temperature(24.5)
                .freeHeapInternal(1024)
                .uptimeS(900)
                .createdAt(LocalDateTime.parse("2026-09-25T09:00:00"))
                .build();

        JsonNode json = new ObjectMapper().valueToTree(DeviceTelemetrySummary.from(sample));

        assertThat(json.at("/wifi/rssi").asInt()).isEqualTo(-42);
        assertThat(json.at("/wifi/ip").asText()).isEqualTo("192.0.2.1");
        assertThat(json.at("/memory/freeHeapInternal").asInt()).isEqualTo(1024);
        assertThat(json.at("/temperature/celsius").asDouble()).isEqualTo(24.5);
        assertThat(json.at("/power/supported").isNull()).isTrue();
        assertThat(json.at("/uptimeS").asInt()).isEqualTo(900);
        assertThat(json.at("/lastHeartbeatAt").asText()).isEqualTo("2026-09-25T09:00");
    }
}
