package com.zwbd.agentnexus.sdui.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService;
import com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService.ExportProjection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService.TriggerProjection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService.TriggerValue;
import com.zwbd.agentnexus.sdui.orchestration.trigger.ExternalTriggerService;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerOutcome;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Stateless Streamable HTTP MCP endpoint for deployed business triggers. */
@RestController
@RequestMapping("/api/v1/sdui/mcp/businesses")
@RequiredArgsConstructor
public class BusinessMcpController {
    private static final String PROTOCOL_VERSION = "2025-11-25";
    private static final String CREDENTIAL_HEADER = "X-AgentNexus-Credential";

    private final BusinessUsageQueryService usage;
    private final ExternalTriggerService triggers;
    private final ObjectMapper objectMapper;

    @PostMapping(value = "/{businessId}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<?> handle(@PathVariable String businessId,
                                    @RequestHeader(value = CREDENTIAL_HEADER, required = false) String credential,
                                    @RequestBody Map<String, Object> request) {
        Object id = request.get("id");
        String method = request.get("method") instanceof String value ? value : "";
        if ("notifications/initialized".equals(method)) return ResponseEntity.accepted().build();
        if ("initialize".equals(method)) {
            return json(rpc(id, "result", Map.of(
                    "protocolVersion", PROTOCOL_VERSION,
                    "capabilities", Map.of("tools", Map.of("listChanged", false)),
                    "serverInfo", Map.of("name", "AgentNexus " + businessId, "version", "1.0.0"))));
        }
        if ("ping".equals(method)) return json(rpc(id, "result", Map.of()));
        if ("tools/list".equals(method)) return json(rpc(id, "result", Map.of("tools", listTools(businessId))));
        if ("tools/call".equals(method)) return json(rpc(id, "result", callTool(businessId, credential, request.get("params"))));
        return json(rpcError(id, -32601, "Method not found: " + method));
    }

    private List<Map<String, Object>> listTools(String businessId) {
        ExportProjection projection = usage.export(businessId).orElse(null);
        if (projection == null) return List.of();
        Map<String, TriggerProjection> unique = new LinkedHashMap<>();
        projection.instances().forEach(instance -> instance.triggers().forEach(trigger -> unique.putIfAbsent(trigger.name(), trigger)));
        return unique.values().stream().map(trigger -> {
            Map<String, Object> properties = new LinkedHashMap<>();
            for (TriggerValue value : trigger.values()) {
                properties.put(value.name(), schema(value));
            }
            Map<String, Object> inputSchema = new LinkedHashMap<>();
            inputSchema.put("type", "object");
            inputSchema.put("properties", properties);
            inputSchema.put("required", trigger.values().stream().filter(TriggerValue::required).map(TriggerValue::name).toList());
            inputSchema.put("additionalProperties", false);
            Map<String, Object> tool = new LinkedHashMap<>();
            tool.put("name", trigger.name());
            tool.put("description", "触发业务环节 " + trigger.flowKey() + "。提供的值会直接传入已部署业务。" );
            tool.put("inputSchema", inputSchema);
            tool.put("annotations", Map.of("readOnlyHint", false, "destructiveHint", true, "openWorldHint", false));
            tool.put("outputSchema", Map.of("type", "object", "properties", Map.of(
                    "invocation", Map.of("type", "object"), "code", Map.of("type", "string"),
                    "message", Map.of("type", "string")), "additionalProperties", true));
            return tool;
        }).toList();
    }

    private Map<String, Object> callTool(String businessId, String credential, Object rawParams) {
        Map<?, ?> params = rawParams instanceof Map<?, ?> map ? map : Map.of();
        String name = params.get("name") instanceof String value ? value : "";
        Map<?, ?> arguments = params.get("arguments") instanceof Map<?, ?> map ? map : Map.of();
        ExportProjection projection = usage.export(businessId).orElse(null);
        TriggerProjection trigger = projection == null ? null : projection.instances().stream()
                .flatMap(instance -> instance.triggers().stream()).filter(item -> item.name().equals(name)).findFirst().orElse(null);
        if (trigger == null) return toolError("未知业务触发器：" + name);
        Map<String, Object> values = new LinkedHashMap<>();
        arguments.forEach((key, value) -> { if (key instanceof String string) values.put(string, value); });
        TriggerOutcome outcome = triggers.accept(businessId, name, credential,
                UUID.randomUUID().toString(), values);
        Object result = objectMapper.valueToTree(outcome);
        return Map.of("content", List.of(Map.of("type", "text", "text", toJson(result))),
                "structuredContent", result,
                "isError", outcome instanceof TriggerOutcome.Rejected
                        || outcome instanceof TriggerOutcome.Accepted accepted
                        && "failed".equalsIgnoreCase(accepted.invocation().status()));
    }

    private static Map<String, Object> schema(TriggerValue value) {
        Map<String, Object> schema = new LinkedHashMap<>();
        String type = value.type() == null ? "string" : value.type();
        switch (type) {
            case "number" -> schema.put("type", "number");
            case "series" -> { schema.put("type", "array"); schema.put("items", Map.of("type", "number")); }
            default -> schema.put("type", "string");
        }
        if (value.description() != null && !value.description().isBlank()) schema.put("description", value.description());
        return schema;
    }

    private static Map<String, Object> toolError(String message) {
        return Map.of("content", List.of(Map.of("type", "text", "text", message)), "isError", true);
    }

    private String toJson(Object value) {
        try { return objectMapper.writeValueAsString(value); }
        catch (Exception ignored) { return String.valueOf(value); }
    }

    private static Map<String, Object> rpc(Object id, String key, Object value) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("jsonrpc", "2.0"); response.put("id", id); response.put(key, value);
        return response;
    }

    private static Map<String, Object> rpcError(Object id, int code, String message) {
        return rpc(id, "error", Map.of("code", code, "message", message));
    }

    private static Map<String, Object> rpcError(Object id, String message) { return rpcError(id, -32602, message); }

    private static ResponseEntity<Map<String, Object>> json(Map<String, Object> body) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
