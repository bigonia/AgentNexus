package com.zwbd.agentnexus.sdui.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CapabilityControllerTest {

    @Test
    void actionsResponseUsesTypedEnvelopeWithExistingWireKeys() {
        CapabilityManagementQuery capabilities = mock(CapabilityManagementQuery.class);
        when(capabilities.online("device-1")).thenReturn(true);
        when(capabilities.documentedActions("device-1")).thenReturn(List.of(
                new CapabilityManagementQuery.ActionProjection("system.reboot", List.of("request"),
                        false, true, List.of(), "reboot", List.of())));

        JsonNode json = new ObjectMapper().valueToTree(new CapabilityController(capabilities).actions("device-1"));

        assertThat(json.at("/data/deviceId").asText()).isEqualTo("device-1");
        assertThat(json.at("/data/online").asBoolean()).isTrue();
        assertThat(json.at("/data/actions/0/name").asText()).isEqualTo("system.reboot");
    }

    @Test
    void triggersResponseUsesTypedEnvelopeWithExistingWireKeys() {
        CapabilityManagementQuery capabilities = mock(CapabilityManagementQuery.class);
        when(capabilities.online("device-1")).thenReturn(false);
        when(capabilities.triggers("device-1")).thenReturn(List.of(
                new CapabilityManagementQuery.TriggerProjection("button.ok", "button", true, 2)));

        JsonNode json = new ObjectMapper().valueToTree(new CapabilityController(capabilities).triggers("device-1"));

        assertThat(json.at("/data/deviceId").asText()).isEqualTo("device-1");
        assertThat(json.at("/data/online").asBoolean()).isFalse();
        assertThat(json.at("/data/triggers/0/id").asText()).isEqualTo("button.ok");
    }
}
