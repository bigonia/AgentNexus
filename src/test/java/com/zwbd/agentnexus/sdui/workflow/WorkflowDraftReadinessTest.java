package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.display.CustomPageValidator;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowDraftReadinessTest {
    @Test
    void undeployedLuaPageCanBeSavedButCannotPassRuntimeReview() throws Exception {
        var mapper = new ObjectMapper();
        var devices = mock(AgentDeviceService.class);
        var capabilities = mock(CapabilityQueryService.class);
        var pages = mock(CustomPageValidator.class);
        var actions = mock(WorkflowV2Actions.class, CALLS_REAL_METHODS);
        when(devices.ownsDevice("device")).thenReturn(true);
        when(capabilities.knownSchemaOf("device")).thenReturn(Optional.empty());
        when(pages.custom("custom.dice")).thenReturn(true);
        when(pages.template("device", "custom.dice")).thenThrow(new IllegalArgumentException("未部署"));
        var protocol = new WorkflowV2Protocol(mapper, null, actions, devices, capabilities, null, pages, null, null);
        var definition = mapper.readTree("""
                {"name":"dice", "devices":{"local":"device"}, "trigger":{"type":"external"},
                 "views":{"main":{"device":"local","sectionType":"custom.dice","fields":{"value":1}}},
                 "actions":[{"id":"off","type":"call","device":"local","action":"light.off","with":{}}]}
                """);
        assertThat(protocol.reviewDraft(definition)).containsEntry("ok", true).containsEntry("deviceCompatibilityChecked", false);
        assertThat(protocol.review(definition)).containsEntry("ok", false);
    }
}
