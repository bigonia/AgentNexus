package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.agent.AgentAccessProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Management endpoint, accessible only with platform login credentials. */
@RestController
@RequestMapping("/api/v1/sdui/agent-access")
@RequiredArgsConstructor
public class AgentAccessConfigController {

    private final AgentAccessProperties properties;

    @GetMapping("/config")
    public ApiResponse<Map<String, String>> config() {
        return ApiResponse.ok(properties.endpoints());
    }
}
