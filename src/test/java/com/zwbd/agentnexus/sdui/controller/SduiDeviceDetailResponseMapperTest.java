package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.device.model.DeviceDetailView;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class SduiDeviceDetailResponseMapperTest {

    @Test
    void mapsApplicationDetailViewToTheExistingPublicResponseShape() {
        LocalDateTime createdAt = LocalDateTime.parse("2026-09-25T10:00:00");
        DeviceDetailView view = new DeviceDetailView("device-1", "Kitchen", "notes", "ONLINE", "CLAIMED",
                "LCD085", "2", "3", "hash", "SYNCED", true, null, null,
                null, null, 2, 40L, null, null, createdAt, null);

        var response = SduiDeviceDetailResponseMapper.from(view);

        assertEquals("device-1", response.getDeviceId());
        assertEquals("Kitchen", response.getName());
        assertEquals("LCD085", response.getBoard());
        assertEquals(createdAt, response.getCreatedAt());
        assertNull(response.getLastTelemetry());
    }
}
