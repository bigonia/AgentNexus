package com.zwbd.agentnexus.sdui.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BoardTypeControllerTest {

    @Test
    void boardActionsUseTypedProjectionAndExistingWireShape() {
        CapabilityManagementQuery capabilities = mock(CapabilityManagementQuery.class);
        when(capabilities.boardDeviceSelection("lcd085")).thenReturn(
                new CapabilityManagementQuery.BoardDeviceSelection(true, Optional.of("device-1"), true));
        when(capabilities.actions("device-1")).thenReturn(List.of(
                new CapabilityManagementQuery.ActionProjection("feedback.rgb.off", List.of("binding"),
                        true, false, List.of(), null, null)));

        JsonNode json = new ObjectMapper().valueToTree(new BoardTypeController(capabilities).actions("lcd085"));

        assertThat(json.at("/data/board").asText()).isEqualTo("lcd085");
        assertThat(json.at("/data/exampleDeviceId").asText()).isEqualTo("device-1");
        assertThat(json.at("/data/online").asBoolean()).isTrue();
        assertThat(json.at("/data/actions/0/name").asText()).isEqualTo("feedback.rgb.off");
    }

    @Test
    void boardTriggersUseTypedProjectionAndExistingWireShape() {
        CapabilityManagementQuery capabilities = mock(CapabilityManagementQuery.class);
        when(capabilities.boardDeviceSelection("lcd085")).thenReturn(
                new CapabilityManagementQuery.BoardDeviceSelection(true, Optional.of("device-1"), false));
        when(capabilities.triggers("device-1")).thenReturn(List.of(
                new CapabilityManagementQuery.TriggerProjection("button.ok", "button", true, 2)));

        JsonNode json = new ObjectMapper().valueToTree(new BoardTypeController(capabilities).triggers("lcd085"));

        assertThat(json.at("/data/board").asText()).isEqualTo("lcd085");
        assertThat(json.at("/data/exampleDeviceId").asText()).isEqualTo("device-1");
        assertThat(json.at("/data/online").asBoolean()).isFalse();
        assertThat(json.at("/data/triggers/0/id").asText()).isEqualTo("button.ok");
    }
}
