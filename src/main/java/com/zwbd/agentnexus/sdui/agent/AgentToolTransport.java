package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionEditConflictException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Supplier;

/** Common transport for account-scoped authoring and deployment tools. */
@Component
@RequiredArgsConstructor
public class AgentToolTransport {
    private final ObjectMapper mapper;

    public ResponseEntity<Map<String, Object>> http(String operation, Map<String, Object> arguments,
                                                   BiFunction<String, Map<String, Object>, Object> execute) {
        try {
            return ResponseEntity.ok(normalize(execute.apply(operation, arguments)));
        } catch (IllegalArgumentException | IllegalStateException | BusinessDefinitionEditConflictException | AgentDeploymentService.OperationFailure | com.zwbd.agentnexus.sdui.scene.TerminalSceneService.SceneFailure e) {
            return ResponseEntity.status(status(e)).body(failure(e));
        }
    }

    @SuppressWarnings("unchecked")
    public ResponseEntity<?> mcp(Map<String, Object> request, String serverName,
                                 Supplier<List<Map<String, Object>>> tools,
                                 BiFunction<String, Map<String, Object>, Object> execute) {
        Object id = request.get("id");
        if (!"2.0".equals(request.get("jsonrpc")) || !(request.get("method") instanceof String method)) {
            return rpc(id, "error", Map.of("code", -32600, "message", "Invalid Request"));
        }
        if (!request.containsKey("id")) return ResponseEntity.accepted().build();
        return switch (method) {
            case "initialize" -> rpc(id, "result", Map.of("protocolVersion", "2025-11-25",
                    "capabilities", Map.of("tools", Map.of("listChanged", false)),
                    "serverInfo", Map.of("name", serverName, "version", "1.0.0")));
            case "ping" -> rpc(id, "result", Map.of());
            case "tools/list" -> rpc(id, "result", Map.of("tools", tools.get()));
            case "tools/call" -> {
                if (!(request.get("params") instanceof Map<?, ?> params) || !(params.get("name") instanceof String name)
                        || params.get("arguments") != null && !(params.get("arguments") instanceof Map<?, ?>)) {
                    yield rpc(id, "error", Map.of("code", -32602, "message", "Invalid tool parameters"));
                }
                Map<String, Object> args = params.get("arguments") instanceof Map<?, ?> values
                        ? (Map<String, Object>) values : Map.of();
                Map<String, Object> result;
                try {
                    result = normalize(execute.apply(name, args));
                } catch (IllegalArgumentException | IllegalStateException | BusinessDefinitionEditConflictException | AgentDeploymentService.OperationFailure | com.zwbd.agentnexus.sdui.scene.TerminalSceneService.SceneFailure e) {
                    result = failure(e);
                }
                yield rpc(id, "result", Map.of("isError", !Boolean.TRUE.equals(result.get("ok")),
                        "structuredContent", result, "content", List.of(Map.of("type", "text", "text", json(result)))));
            }
            default -> rpc(id, "error", Map.of("code", -32601, "message", "Method not found"));
        };
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> normalize(Object value) {
        var node = mapper.valueToTree(value);
        Map<String, Object> result = node.isObject() ? mapper.convertValue(node, LinkedHashMap.class)
                : new LinkedHashMap<>(Map.of("result", value));
        // Optional envelope strings must be absent, rather than null, for MCP outputSchema validation.
        for (String key : List.of("error", "reason")) {
            if (result.containsKey(key) && result.get(key) == null) result.remove(key);
        }
        String state = String.valueOf(result.getOrDefault("state", ""));
        boolean failed = (Boolean.FALSE.equals(result.get("ok")) || Boolean.FALSE.equals(result.get("revisionMatches"))) || List.of("failed", "unknown", "cancelled", "expired").contains(state);
        result.put("ok", !failed);
        if(Boolean.TRUE.equals(result.get("available")) && result.containsKey("leaseToken")) {
            result.put("nextAction","处理input，必要时processing_renew续租，最后processing_complete提交output或error；不要重新执行已产生未知效果的任务");
        } else if(state.equals("waiting_processor")) {
            result.put("nextAction","等待注册执行端领取处理任务；可按taskId查询processing_get_task。MCP不会自动唤醒离线Agent");
        } else if(state.equals("result_ready")) {
            result.put("nextAction","查看reason；设备和资源正常后可继续。若应用已切走，先打开应用再workflow_resume(runId)");
        } else if (result.containsKey("runId")) {
            result.put("nextAction", Boolean.TRUE.equals(result.get("finished"))
                    ? "unknown".equals(state) ? "核对步骤 detail 和设备状态；不要更换 requestId 重放"
                    : "查看 steps 的确认点；succeeded 不代表声音播放结束"
                    : "调用 workflow_get_run(runId)，直到 finished=true");
        } else if (result.containsKey("problems") && failed) {
            result.put("nextAction", "按 problems 中的 path 和 stepId 修正完整定义，再 review；校验通过后 save");
        }
        return result;
    }

    public static Map<String, Object> outputSchema() {
        return Map.of("type", "object", "properties", Map.of(
                "ok", Map.of("type", "boolean"), "result", Map.of(),
                "error", Map.of("type", "string"), "reason", Map.of("type", "string")),
                "required", List.of("ok"), "additionalProperties", true);
    }

    public static int status(RuntimeException error) {
        if (error instanceof AgentDeploymentService.OperationFailure failure) return failure.status;
        if (error instanceof BusinessDefinitionEditConflictException || error instanceof IllegalStateException
                || error instanceof com.zwbd.agentnexus.sdui.scene.TerminalSceneService.SceneFailure) return 409;
        if (error instanceof BusinessAuthoringService.Missing) return 404;
        if (error instanceof BusinessAuthoringService.InvalidCandidate) return 422;
        return 400;
    }

    public static Map<String, Object> failure(RuntimeException error) {
        String code = error instanceof com.zwbd.agentnexus.sdui.preview.LuaPreviewException preview ? preview.code
                : error instanceof AgentDeploymentService.OperationFailure failure ? failure.code
                : error instanceof com.zwbd.agentnexus.sdui.scene.TerminalSceneService.SceneFailure scene ? scene.code
                : error instanceof BusinessDefinitionEditConflictException ? "revision_conflict"
                : switch (status(error)) {
            case 409 -> "state_conflict";
            case 404 -> "not_found";
            case 422 -> "invalid_candidate";
            default -> "invalid_arguments";
        };
        var result = new LinkedHashMap<String, Object>();
        result.put("ok", false);
        result.put("error", code);
        result.put("reason", error.getMessage() == null ? code : error.getMessage());
        result.put("nextAction", "revision_conflict".equals(code) ? "重新读取定义，合并后按新修订校验并保存" : "根据 reason 修正参数或处理设备状态；结果不明时先查询，不盲目重放");
        if (error instanceof AgentDeploymentService.OperationFailure failure) {
            result.put("nextAction", "根据 reason 与 detail 修正请求；结果不明先查询，重试须保留原 requestId 或 idempotencyKey");
            if (failure.detail != null) result.put("detail", failure.detail);
        }
        if (AgentOutcome.unknown(code, error.getMessage())) {
            result.put("state", "unknown");
            result.put("nextAction", "结果未确认；查询已有 operationId/runId 或 workflow_status，不更换 requestId 重放；启用结果不明可显式 disable 清理后再启用");
        }
        if (error instanceof BusinessAuthoringService.InvalidCandidate candidate) result.put("review", candidate.review);
        return result;
    }

    private static ResponseEntity<Map<String, Object>> rpc(Object id, String field, Object value) {
        var result = new LinkedHashMap<String, Object>();
        result.put("jsonrpc", "2.0");
        result.put("id", id);
        result.put(field, value);
        return ResponseEntity.ok(result);
    }

    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
    }
}
