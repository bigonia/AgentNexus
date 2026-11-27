package com.zwbd.agentnexus.sdui.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.AgentMcpGateway;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One MCP endpoint with task guidance, progressive discovery and authorized invocation. */
@RestController
@RequestMapping("/api/v1/sdui/mcp/agent")
@RequiredArgsConstructor
public class AgentMcpController {
    private final AgentMcpGateway presentation;
    private final ObjectMapper mapper;

    @GetMapping
    public ResponseEntity<Void> stream() { return ResponseEntity.status(405).build(); }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> handle(@RequestBody Map<String, Object> request) {
        Object id = request.get("id");
        if (!"2.0".equals(request.get("jsonrpc")) || !(request.get("method") instanceof String method))
            return rpc(id, "error", Map.of("code", -32600, "message", "Invalid Request"));
        if (!request.containsKey("id")) return ResponseEntity.accepted().build();
        return switch (method) {
            case "initialize" -> rpc(id, "result", Map.of("protocolVersion", "2025-11-25",
                    "capabilities", Map.of("tools", Map.of("listChanged", false)),
                    "serverInfo", Map.of("name", "AgentNexus", "version", "4.0.0"),
                    "instructions", "先 nexus_guide(topic=overview) 了解场景与边界。nexus_discover 无参数获取已授权分组，group/query 按页查摘要，name 获取单个操作准确契约；用 nexus_read 或 nexus_execute 执行。只按任务需要读取指南和契约，不拉取全部能力。先查询当前用户和设备；没有设备时凭用户绑定码认领。保持 requestId 与修订，结果不明先查询，禁止盲目重放。页面模块部署不自动重启，重启必须用户明确同意中断当前操作。"));
            case "ping" -> rpc(id, "result", Map.of());
            case "tools/list" -> rpc(id, "result", Map.of("tools", presentation.tools()));
            case "tools/call" -> call(id, request.get("params"));
            default -> rpc(id, "error", Map.of("code", -32601, "message", "Method not found"));
        };
    }

    @SuppressWarnings("unchecked")
    private ResponseEntity<?> call(Object id, Object raw) {
        if (!(raw instanceof Map<?, ?> params) || !(params.get("name") instanceof String name)
                || params.get("arguments") != null && !(params.get("arguments") instanceof Map<?, ?>))
            return rpc(id, "error", Map.of("code", -32602, "message", "Invalid tool parameters"));
        Map<String, Object> result;
        try {
            result = presentation.execute(name, params.get("arguments") instanceof Map<?, ?> args ? (Map<String, Object>) args : Map.of());
        } catch (AgentDeploymentService.OperationFailure e) {
            result = AgentToolTransport.failure(e);
        } catch (TerminalSceneService.SceneFailure e) {
            result = AgentToolTransport.failure(e);
        } catch (IllegalArgumentException | IllegalStateException | com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionEditConflictException e) {
            result = AgentToolTransport.failure(e);
        }
        if (Boolean.FALSE.equals(result.get("ok")) && "invalid_arguments".equals(result.get("error"))
                && params.get("arguments") instanceof Map<?, ?> input && input.get("operation") instanceof String operation) {
            result = new LinkedHashMap<>(result);
            result.put("contractLookup", Map.of("name", "nexus_discover", "arguments", Map.of("name", operation)));
        }
        var content = new ArrayList<Map<String, Object>>();
        var structured = new LinkedHashMap<>(result);
        if (structured.get("detail") instanceof Map<?, ?> detail && detail.get("previewPng") instanceof List<?> previews) {
            var cleaned = new LinkedHashMap<>(detail);
            cleaned.remove("previewPng"); structured.put("detail", cleaned);
            previews.forEach(png -> content.add(Map.of("type", "image", "mimeType", "image/png", "data", png)));
        }
        try { content.add(0, Map.of("type", "text", "text", mapper.writeValueAsString(structured))); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException("结果序列化失败", e); }
        return rpc(id, "result", Map.of("content", content, "structuredContent", structured, "isError", Boolean.FALSE.equals(result.get("ok"))));
    }

    private static ResponseEntity<Map<String, Object>> rpc(Object id, String key, Object value) {
        var response = new LinkedHashMap<String, Object>();
        response.put("jsonrpc", "2.0"); response.put("id", id); response.put(key, value);
        return ResponseEntity.ok(response);
    }
}
