package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.resource.device.LuaUiService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.concurrent.ExecutionException;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class LuaUiControllerTest {
    @Test
    void connectionLossDuringDisableReturnsAnActionableAdmissionError() throws Exception {
        var service = mock(LuaUiService.class);
        when(service.disable("device")).thenThrow(new IllegalStateException("调试操作未完成",
                new ExecutionException(new IllegalArgumentException("请先上传并刷新终端 Lua 资源清单"))));
        var mvc = MockMvcBuilders.standaloneSetup(new LuaUiController(service)).build();

        mvc.perform(post("/api/v1/sdui/devices/device/lua-ui/disable")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40900))
                .andExpect(jsonPath("$.message").value("请先上传并刷新终端 Lua 资源清单"));
    }
}
