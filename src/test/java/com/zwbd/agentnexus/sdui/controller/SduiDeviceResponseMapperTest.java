package com.zwbd.agentnexus.sdui.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SduiDeviceResponseMapperTest {

    @Test
    void mapsApplicationProfileToPublicResponseWithoutPersistenceSecrets() {
        DeviceProfile profile = new DeviceProfile("device-1", "Kitchen", "ONLINE", "CLAIMED", "notes",
                LocalDateTime.parse("2026-09-25T12:00:00"), "session-1", 3, 120L,
                null, LocalDateTime.parse("2026-09-25T11:00:00"), LocalDateTime.parse("2026-09-24T10:00:00"));

        ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
        JsonNode json = mapper.valueToTree(SduiDeviceResponseMapper.from(profile));

        assertEquals("device-1", json.get("deviceId").asText());
        assertEquals("Kitchen", json.get("name").asText());
        assertEquals("CLAIMED", json.get("registrationStatus").asText());
        assertFalse(json.has("ownerUserId"));
        assertFalse(json.has("claimCode"));
    }
}
