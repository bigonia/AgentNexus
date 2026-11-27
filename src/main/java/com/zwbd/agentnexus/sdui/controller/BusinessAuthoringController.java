package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import com.zwbd.agentnexus.sdui.agent.BusinessAuthoringService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** Independent authenticated authoring and deployment surfaces over shared HTTP/MCP transport. */
@RestController
@RequiredArgsConstructor
public class BusinessAuthoringController {
    private final BusinessAuthoringService authoring;
    private final AgentDeploymentService deployment;
    private final AgentToolTransport transport;

    @GetMapping("/api/v1/sdui/agent-authoring/tools")
    public Map<String, Object> tools() { return Map.of("tools", authoring.tools()); }

    @PostMapping("/api/v1/sdui/agent-authoring/{operation}")
    public ResponseEntity<Map<String, Object>> execute(@PathVariable String operation, @RequestBody Map<String, Object> arguments) {
        return transport.http(operation, arguments, authoring::execute);
    }

    @GetMapping("/api/v1/sdui/agent-deployment/tools")
    public Map<String, Object> deploymentTools() { return Map.of("tools", deployment.tools()); }

    @PostMapping("/api/v1/sdui/agent-deployment/{operation}")
    public ResponseEntity<Map<String, Object>> deploy(@PathVariable String operation, @RequestBody Map<String, Object> arguments) {
        return transport.http(operation, arguments, deployment::execute);
    }

}
