package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations;
import com.zwbd.agentnexus.sdui.v2.debug.DebugRequest;
import com.zwbd.agentnexus.sdui.v2.debug.DebugRequestResult;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations.BusinessConfigStatus;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations.TransportDiagnostics;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations.AudioDiagnostics;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class DebugControllerTest {

    @Test
    void rejectedDebugOperationReturnsBusinessErrorEnvelope() throws Exception {
        DebugOperations operations = mock(DebugOperations.class);
        when(operations.request(eq("device-1"), org.mockito.ArgumentMatchers.any()))
                .thenThrow(new com.zwbd.agentnexus.sdui.v2.debug.DebugOperationCatalog.Rejected("不支持的调试操作"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new DebugController(operations)).build();
        mvc.perform(post("/api/v1/sdui/debug/device-1/request")
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"business.reset\",\"params\":{}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40000))
                .andExpect(jsonPath("$.message").value("不支持的调试操作"));
    }

    @Test
    void exposesBusinessConfigStatusForDeviceDebugging() throws Exception {
        DebugOperations operations = mock(DebugOperations.class);
        when(operations.businessConfigStatus("device-1")).thenReturn(new BusinessConfigStatus(
                "device-1", true, true, "deployment-1", 2, java.time.Instant.parse("2026-09-25T01:00:00Z"),
                false, 2, 3, java.util.List.of("home", "settings")));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new DebugController(operations)).build();

        mvc.perform(get("/api/v1/sdui/debug/device-1/business/config-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.instanceCount").value(2))
                .andExpect(jsonPath("$.data.confirmedByDevice").value(false))
                .andExpect(jsonPath("$.data.sceneIds[1]").value("settings"));
    }

    @Test
    void exposesPerDeviceTransportDiagnostics() throws Exception {
        DebugOperations operations = mock(DebugOperations.class);
        when(operations.transportDiagnostics("device-1")).thenReturn(new TransportDiagnostics(
                "device-1", "current_connection", true, 2, 1, 3L, 4L, 5L));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new DebugController(operations)).build();

        mvc.perform(get("/api/v1/sdui/debug/device-1/transport/diagnostics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.deviceId").value("device-1"))
                .andExpect(jsonPath("$.data.counterWindow").value("current_connection"))
                .andExpect(jsonPath("$.data.pendingRequests").value(2))
                .andExpect(jsonPath("$.data.rejectedEnvelopes").value(3))
                .andExpect(jsonPath("$.data.droppedCanvasFrames").value(5));
    }

    @Test
    void exposesPerDeviceAudioStreamStateAndTerminalReason() throws Exception {
        DebugOperations operations = mock(DebugOperations.class);
        var audio = new com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.StreamState(
                com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.DOWNLINK,
                com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.State.ABNORMAL,
                100L, 250L, 2048L, "playback_timeout");
        when(operations.audioDiagnostics("device-1")).thenReturn(
                new AudioDiagnostics("device-1", "current_connection", true, audio));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new DebugController(operations)).build();

        mvc.perform(get("/api/v1/sdui/debug/device-1/audio/state"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.online").value(true))
                .andExpect(jsonPath("$.data.stateWindow").value("current_connection"))
                .andExpect(jsonPath("$.data.stream.direction").value("DOWNLINK"))
                .andExpect(jsonPath("$.data.stream.state").value("ABNORMAL"))
                .andExpect(jsonPath("$.data.stream.bytesReceived").value(2048))
                .andExpect(jsonPath("$.data.stream.endReason").value("playback_timeout"));
    }

    @Test
    void bindsApplicationRequestAndReturnsTypedResultWithoutDependingOnV2Implementation() throws Exception {
        DebugOperations operations = mock(DebugOperations.class);
        when(operations.request(eq("device-1"), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new DebugRequestResult("request-1", "system.reboot", true,
                        null, true, true, java.util.Map.of("accepted", true)));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new DebugController(operations)).build();

        mvc.perform(post("/api/v1/sdui/debug/device-1/request")
                        .contentType("application/json")
                        .content("{\"name\":\"system.reboot\",\"params\":{\"reason\":\"test\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.requestId").value("request-1"))
                .andExpect(jsonPath("$.data.ok").value(true))
                .andExpect(jsonPath("$.data.extra.accepted").value(true));

        verify(operations).request(eq("device-1"), argThat((DebugRequest request) ->
                request.name().equals("system.reboot") && "test".equals(request.params().get("reason"))));
    }
}
