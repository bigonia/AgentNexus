package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.agent.AgentContentService;
import com.zwbd.agentnexus.sdui.agent.AgentMcpService;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;

/** HTTP and MCP use the same validated use cases. Files stay outside model context. */
@RestController
@RequestMapping("/api/v1/sdui/agent")
@RequiredArgsConstructor
public class AgentAccessController {
    private final AgentMcpService presentation;
    private final AgentContentService content;
    private final com.zwbd.agentnexus.sdui.agent.AgentMcpGateway gateway;

    @PostMapping("/home/execution")
    public ResponseEntity<?> homeExecution(@RequestBody Map<String, Object> arguments) {
        try { return response(gateway.execute("nexus_execute", Map.of("operation", "page_report_execution", "arguments", arguments))); }
        catch (AgentDeploymentService.OperationFailure e) { return ResponseEntity.status(e.status).body(AgentToolTransport.failure(e)); }
        catch (TerminalSceneService.SceneFailure e) { return ResponseEntity.status(409).body(Map.of("ok", false, "error", e.code, "reason", e.getMessage())); }
        catch (IllegalArgumentException e) { return ResponseEntity.badRequest().body(Map.of("ok", false, "error", "invalid_arguments", "reason", e.getMessage())); }
    }

    @GetMapping("/tools")
    public Object tools() { return Map.of("tools", presentation.tools()); }

    @GetMapping("/devices")
    public ResponseEntity<?> devices() { return execute("list_devices", Map.of()); }

    @GetMapping("/operations/{operationId}")
    public ResponseEntity<?> operation(@PathVariable String operationId) { return execute("get_operation", Map.of("operationId", operationId)); }

    @PostMapping("/actions/{operation}")
    public ResponseEntity<?> execute(@PathVariable String operation, @RequestBody Map<String, Object> arguments) {
        try { return response(presentation.execute(operation, arguments)); }
        catch (AgentDeploymentService.OperationFailure e) { return ResponseEntity.status(e.status).body(AgentToolTransport.failure(e)); }
        catch (TerminalSceneService.SceneFailure e) { return ResponseEntity.status(409).body(Map.of("ok", false, "error", e.code, "reason", e.getMessage())); }
        catch (IllegalArgumentException e) { return ResponseEntity.badRequest().body(Map.of("ok", false, "error", "invalid_arguments", "reason", e.getMessage())); }
        catch (IllegalStateException e) { return ResponseEntity.status(409).body(Map.of("ok", false, "error", "operation_rejected", "reason", e.getMessage())); }
    }

    @PostMapping(value = "/files", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> upload(@RequestPart("file") MultipartFile file) throws IOException {
        if (file.getSize() > AgentContentService.MAX_FILE_BYTES) return ResponseEntity.status(413).body(Map.of("ok", false, "reason", "文件不能超过16 MiB"));
        try (var stream = file.getInputStream()) { return ResponseEntity.ok(content.upload(file.getOriginalFilename(), stream)); }
        catch (IllegalArgumentException e) { return ResponseEntity.badRequest().body(Map.of("ok", false, "reason", e.getMessage())); }
        catch (IllegalStateException e) { return ResponseEntity.status(409).body(Map.of("ok", false, "reason", e.getMessage())); }
    }

    private ResponseEntity<?> response(Map<String, Object> result) {
        boolean finished = Boolean.TRUE.equals(result.get("finished"));
        if (Boolean.FALSE.equals(result.get("ok"))) return ResponseEntity.status(409).body(result);
        return ResponseEntity.status(result.containsKey("operationId") && !finished ? 202 : 200).body(result);
    }
}
