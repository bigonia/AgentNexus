package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.device.runtime.TerminalRuntimeService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.List;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TerminalRuntimeControllerTest {
    private TerminalRuntimeService.Status runtimeStatus() {
        return new TerminalRuntimeService.Status("device", true, Instant.parse("2026-10-10T08:00:00Z"),
                new TerminalRuntimeService.Configuration("confirmed"),
                new TerminalRuntimeService.View("section", "home", "lighting", "menu", true),
                List.of(new TerminalRuntimeService.Business("lighting", "business", "灯光控制", 1)));
    }

    @Test
    void exposesTheUnifiedRuntimeResponseForReadingAndSavingOrder() throws Exception {
        var service = mock(TerminalRuntimeService.class);
        when(service.status("device")).thenReturn(runtimeStatus());
        when(service.setBusinessOrder("device", List.of("lighting"))).thenReturn(runtimeStatus());
        var mvc = MockMvcBuilders.standaloneSetup(new TerminalRuntimeController(service)).build();
        mvc.perform(get("/api/v1/sdui/devices/device/runtime-status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.configuration.confirmation").value("confirmed"))
                .andExpect(jsonPath("$.data.businesses[0].businessName").value("灯光控制"))
                .andExpect(jsonPath("$.data.view.deploymentId").value("lighting"))
                .andExpect(jsonPath("$.data.configuration.bindingCount").doesNotExist());
        mvc.perform(put("/api/v1/sdui/devices/device/runtime-status/business-order")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"deploymentIds\":[\"lighting\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.businesses[0].deploymentId").value("lighting"));
        verify(service).setBusinessOrder("device", List.of("lighting"));
    }

    @Test
    void reportsOrderApplicationFailureWithoutASuccessPayload() throws Exception {
        var service = mock(TerminalRuntimeService.class);
        when(service.setBusinessOrder("device", List.of("lighting")))
                .thenThrow(new IllegalStateException("device_offline"));
        var mvc = MockMvcBuilders.standaloneSetup(new TerminalRuntimeController(service)).build();
        mvc.perform(put("/api/v1/sdui/devices/device/runtime-status/business-order")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"deploymentIds\":[\"lighting\"]}"))
                .andExpect(jsonPath("$.code").value(40900))
                .andExpect(jsonPath("$.message").value("device_offline"));
    }
}
