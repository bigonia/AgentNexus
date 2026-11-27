package com.zwbd.agentnexus.sdui.app.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import com.zwbd.agentnexus.sdui.app.definition.AppDefinitionStore;
import com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore;
import com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingStore;
import com.zwbd.agentnexus.sdui.workflow.WorkflowV2Actions;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Unified runtime: FIFO serial interpreter with processor-wait checkpoints and explicit resume. */
@Service
@RequiredArgsConstructor
public class AppRuntimeService {
    private final AppDefinitionStore definitions;
    private final AppInstallationStore installations;
    private final AppRunStore runs;
    private final WorkflowV2Actions actions;
    private final AppRunQueue queue;
    private final WorkflowProcessingStore processing;
    private final AppCheckpointStore checkpoints;
    private final ObjectMapper mapper;

    private static final Map<String, Object> ID = Map.of("type", "string", "minLength", 1, "maxLength", 128);
    private static final int MAX_DEPTH = 8;
    private static final int MAX_EXECUTED_STEPS = 256;

    public List<Map<String, Object>> readTools() {
        return List.of(tool("app_run", "按 runId 查询统一业务的运行：状态、结果与错误；等待处理器时返回 taskId 与 result_ready。", object(Map.of("runId", ID), "runId"), true));
    }

    public List<Map<String, Object>> writeTools() {
        return List.of(
                tool("app_invoke", "在安装的 FIFO 串行跑道上排队调用具名操作，传入结构化 input，返回 runId 与 queued 状态。",
                        object(Map.of("installationId", ID, "operation", ID, "input", Map.of("type", "object")), "installationId", "operation", "input"), false),
                tool("app_cancel", "取消仍排队中的运行；已在执行或已终态的运行不能取消。",
                        object(Map.of("runId", ID), "runId"), false),
                tool("app_resume", "在处理器结果就绪（app_run 返回 result_ready）后继续原运行。",
                        object(Map.of("runId", ID), "runId"), false));
    }

    public Object execute(String name, Map<String, Object> args) {
        return switch (name) {
            case "app_invoke" -> invoke((String) args.get("installationId"), (String) args.get("operation"),
                    args.get("input") == null ? mapper.createObjectNode() : mapper.valueToTree(args.get("input")));
            case "app_run" -> run((String) args.get("runId"));
            case "app_cancel" -> cancel((String) args.get("runId"));
            case "app_resume" -> resume((String) args.get("runId"));
            default -> throw new IllegalArgumentException("未知统一业务运行操作");
        };
    }

    private Map<String, Object> invoke(String installationId, String operation, JsonNode input) {
        String userId = GlobalContext.getUserId();
        var installation = installations.get(userId, installationId);
        if (!"installed".equals(installation.status())) throw new OperationFailure("not_installed", 409, "安装已卸载", null);
        if (!installation.enabled()) throw new OperationFailure("disabled", 409, "安装已禁用，请先 app_control(action=enable)", null);
        var definition = definitions.get(installation.appId(), installation.revision()).definition();
        if (!definition.path("operations").has(operation)) throw new OperationFailure("unknown_operation", 400, "安装未声明操作 " + operation, null);

        var run = runs.create(userId, installationId, operation, input);
        boolean accepted = queue.enqueue(installationId, "app:" + operation, () -> executeRun(userId, run.id()));
        if (!accepted) {
            runs.finish(userId, run.id(), "failed", null, "queue_full");
            throw new OperationFailure("queue_full", 429, "该安装运行队列已满，请稍后重试", null);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("runId", run.id());
        result.put("installationId", installationId);
        result.put("operation", operation);
        result.put("status", "queued");
        result.put("nextAction", "使用 app_run(runId) 查询运行结果");
        return result;
    }

    /** 在安装串行跑道上执行一次已排队运行；user 上下文显式传入，不依赖调用线程的 ThreadLocal。 */
    void executeRun(String userId, String runId) {
        var run = runs.get(userId, runId);
        if (!runs.start(userId, runId)) return; // 已取消或终态：不执行
        var installation = installations.get(userId, run.installationId());
        var definition = definitions.get(installation.appId(), installation.revision()).definition();
        GlobalContext.set(GlobalContext.KEY_USER_ID, userId);
        try {
            var runtime = new Runtime(definition, installations.roleBindings(installation),
                    (ObjectNode) installation.state().deepCopy(), userId, runId, installation.id());
            JsonNode result = runOperation(run.operation(), run.input(), runtime, 0);
            installations.setState(installation.id(), runtime.state);
            runs.finish(userId, runId, "succeeded", result, null);
        } catch (WaitingProcessor wait) {
            runs.finish(userId, runId, "waiting_processor", mapper.valueToTree(Map.of("taskId", wait.taskId)), null);
        } catch (OperationFailure failure) {
            runs.finish(userId, runId, "failed", null, failure.getMessage());
        } catch (RuntimeException failure) {
            runs.finish(userId, runId, "failed", null, String.valueOf(failure.getMessage()));
        } finally {
            GlobalContext.clear();
        }
    }

    private Map<String, Object> run(String runId) {
        String userId = GlobalContext.getUserId();
        var run = runs.get(userId, runId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("runId", run.id());
        result.put("installationId", run.installationId());
        result.put("operation", run.operation());
        if ("waiting_processor".equals(run.status())) {
            try {
                var checkpoint = checkpoints.get(userId, runId);
                result.put("taskId", checkpoint.taskId());
                if ("ready".equals(checkpoint.state())) {
                    result.put("status", "result_ready");
                    result.put("terminal", false);
                    result.put("nextAction", "处理结果已就绪，app_resume(runId) 继续原运行");
                } else {
                    result.put("status", "waiting_processor");
                    result.put("terminal", false);
                    result.put("nextAction", "处理器执行中，稍后再次 app_run 查询");
                }
                return result;
            } catch (OperationFailure ignored) {
                // 无检查点：按普通等待处理
            }
        }
        result.put("status", run.status());
        if (run.result() != null) result.put("result", run.result());
        if (run.error() != null) result.put("error", run.error());
        result.put("terminal", !"running".equals(run.status()) && !"waiting_processor".equals(run.status()));
        result.put("nextAction", "running".equals(run.status()) ? "稍后再次 app_run 查询" : "读取 result 与 error");
        return result;
    }

    private Map<String, Object> cancel(String runId) {
        String userId = GlobalContext.getUserId();
        var run = runs.get(userId, runId);
        if (runs.cancelQueued(userId, runId)) return Map.of("ok", true, "runId", runId, "status", "cancelled", "nextAction", "运行已取消，不再执行");
        throw new OperationFailure("not_cancellable", 409, "运行状态为 " + run.status() + "，仅排队中的运行可取消", null);
    }

    private Map<String, Object> resume(String runId) {
        String userId = GlobalContext.getUserId();
        var checkpoint = checkpoints.get(userId, runId);
        if (!"ready".equals(checkpoint.state())) throw new OperationFailure("not_ready", 409, "处理结果尚未就绪或已续接", null);
        if (!checkpoints.markResuming(userId, runId)) throw new OperationFailure("not_ready", 409, "检查点已被其他续接占用", null);
        if (!runs.resume(userId, runId)) throw new OperationFailure("not_ready", 409, "运行不在等待状态", null);
        queue.enqueue(checkpoint.installationId(), "app:resume", () -> resumeRun(userId, runId));
        return Map.of("ok", true, "runId", runId, "status", "running", "nextAction", "续接已入队，使用 app_run(runId) 查询");
    }

    /** 从检查点恢复：把处理器输出写入 steps.<stepId>，继续执行剩余顶层步骤。 */
    void resumeRun(String userId, String runId) {
        var checkpoint = checkpoints.get(userId, runId);
        var run = runs.get(userId, runId);
        var installation = installations.get(userId, run.installationId());
        var definition = definitions.get(installation.appId(), installation.revision()).definition();
        var task = processing.task(checkpoint.taskId(), userId);
        if (!"completed".equals(task.state())) {
            checkpoints.markFinished(userId, runId);
            runs.finish(userId, runId, "failed", null, "处理任务未完成: " + task.state());
            return;
        }
        GlobalContext.set(GlobalContext.KEY_USER_ID, userId);
        try {
            JsonNode input = checkpoint.context().path("input");
            ObjectNode state = (ObjectNode) checkpoint.context().path("state").deepCopy();
            ObjectNode steps = (ObjectNode) checkpoint.context().path("steps").deepCopy();
            steps.set(checkpoint.stepId(), task.output());
            var runtime = new Runtime(definition, installations.roleBindings(installation), state, userId, runId, installation.id());
            var operation = definition.path("operations").path(checkpoint.operation());
            executeSteps(checkpoint.operation(), operation.path("steps"), input, state, steps, runtime, 0, checkpoint.stepIndex() + 1);
            JsonNode result = operation.has("return") ? resolve(operation.path("return"), input, state, steps) : mapper.createObjectNode();
            installations.setState(installation.id(), state);
            runs.finish(userId, runId, "succeeded", result, null);
            checkpoints.markFinished(userId, runId);
        } catch (WaitingProcessor again) {
            runs.finish(userId, runId, "waiting_processor", mapper.valueToTree(Map.of("taskId", again.taskId)), null);
        } catch (OperationFailure failure) {
            runs.finish(userId, runId, "failed", null, failure.getMessage());
            checkpoints.markFinished(userId, runId);
        } catch (RuntimeException failure) {
            runs.finish(userId, runId, "failed", null, String.valueOf(failure.getMessage()));
            checkpoints.markFinished(userId, runId);
        } finally {
            GlobalContext.clear();
        }
    }

    // ── 解释器 ────────────────────────────────────────────────────────────────

    private final class Runtime {
        final JsonNode definition;
        final Map<String, String> roleBindings;
        final ObjectNode state;
        final String userId;
        final String runId;
        final String installationId;
        int executed;
        Runtime(JsonNode definition, Map<String, String> roleBindings, ObjectNode state,
                String userId, String runId, String installationId) {
            this.definition = definition; this.roleBindings = roleBindings; this.state = state;
            this.userId = userId; this.runId = runId; this.installationId = installationId;
        }
    }

    private static final class WaitingProcessor extends RuntimeException {
        final String taskId;
        WaitingProcessor(String taskId) { super("processor_waiting"); this.taskId = taskId; }
    }

    private JsonNode runOperation(String name, JsonNode input, Runtime runtime, int depth) {
        if (depth > MAX_DEPTH) throw new OperationFailure("run_limit", 409, "操作调用深度超过上限", null);
        var operation = runtime.definition.path("operations").path(name);
        if (operation.isMissingNode()) throw new OperationFailure("unknown_operation", 400, "未声明操作 " + name, null);
        ObjectNode steps = mapper.createObjectNode();
        executeSteps(name, operation.path("steps"), input, runtime.state, steps, runtime, depth, 0);
        return operation.has("return") ? resolve(operation.path("return"), input, runtime.state, steps) : mapper.createObjectNode();
    }

    private void executeSteps(String operationName, JsonNode steps, JsonNode input, ObjectNode state,
                              ObjectNode scopedSteps, Runtime runtime, int depth, int startIndex) {
        for (int i = startIndex; i < steps.size(); i++) {
            JsonNode step = steps.get(i);
            if (++runtime.executed > MAX_EXECUTED_STEPS) throw new OperationFailure("run_limit", 409, "运行步骤超过上限", null);
            String kind = step.path("type").asText();
            String id = step.path("id").asText();
            switch (kind) {
                case "call" -> call(step, id, input, state, scopedSteps, runtime, depth);
                case "if" -> executeSteps(operationName, evaluate(step.get("condition"), input, state, scopedSteps) ? step.path("then") : step.path("else"),
                        input, state, scopedSteps, runtime, depth + 1, 0);
                case "process" -> {
                    if (depth > 0) throw new OperationFailure("unsupported_checkpoint", 409, "处理器步骤暂仅支持放在操作顶层，不支持嵌套在 if 或 operation 调用内", null);
                    JsonNode processorInput = resolve(step.path("with"), input, state, scopedSteps);
                    ObjectNode context = mapper.createObjectNode();
                    context.set("input", input);
                    context.set("state", state);
                    context.set("steps", scopedSteps);
                    String taskId = processing.suspendApp(runtime.userId, runtime.runId, runtime.installationId, operationName,
                            step.path("processorId").asText(), step.path("processorRevision").asInt(), id, i, processorInput, context,
                            step.path("timeoutSeconds").asInt());
                    throw new WaitingProcessor(taskId);
                }
                case "state.set" -> state.set(step.path("key").asText(), resolve(step.path("value"), input, state, scopedSteps));
                default -> throw new OperationFailure("invalid_step", 400, "未知步骤类型 " + kind, null);
            }
        }
    }

    private void call(JsonNode step, String id, JsonNode input, ObjectNode state, ObjectNode scopedSteps, Runtime runtime, int depth) {
        String call = step.path("call").asText();
        JsonNode with = step.path("with");
        if (call.startsWith("operation.")) {
            JsonNode output = runOperation(call.substring(10), resolve(with, input, state, scopedSteps), runtime, depth + 1);
            scopedSteps.set(id, output);
            return;
        }
        if (call.equals("page.open")) {
            String pageId = with.path("pageId").asText();
            var view = runtime.definition.path("views").path(pageId);
            String type = view.path("sectionType").asText();
            ObjectNode fields = ((ObjectNode) view.path("fields").deepCopy());
            if (with.has("fields")) with.path("fields").fields().forEachRemaining(e -> fields.set(e.getKey(), resolve(e.getValue(), input, state, scopedSteps)));
            executeAction("display.section", deviceOf(runtime, view.path("role").asText()), Map.of("sectionType", type, "fields", mapper.convertValue(fields, Map.class)));
            scopedSteps.set(id, mapper.createObjectNode());
            return;
        }
        String role = step.has("role") && !step.path("role").asText().isBlank() ? step.path("role").asText() : null;
        String device = role == null ? null : deviceOf(runtime, role);
        Map<String, Object> args = mapper.convertValue(resolve(with, input, state, scopedSteps), Map.class);
        var result = actions.execute(call, device, args, null, () -> { });
        if (!result.ok()) throw new OperationFailure("action_failed", 409, String.valueOf(result.error()), result.detail());
        scopedSteps.set(id, mapper.valueToTree(result.outputs() == null ? Map.of() : result.outputs()));
    }

    private void executeAction(String call, String device, Map<String, Object> args) {
        var result = actions.execute(call, device, args, null, () -> { });
        if (!result.ok()) throw new OperationFailure("action_failed", 409, String.valueOf(result.error()), result.detail());
    }

    private String deviceOf(Runtime runtime, String role) {
        String device = runtime.roleBindings.get(role);
        if (device == null) throw new OperationFailure("unbound_role", 409, "角色 " + role + " 未绑定设备", null);
        return device;
    }

    private boolean evaluate(JsonNode condition, JsonNode input, ObjectNode state, ObjectNode scopedSteps) {
        JsonNode left = resolve(condition.path("left"), input, state, scopedSteps);
        JsonNode right = resolve(condition.path("right"), input, state, scopedSteps);
        String op = condition.path("op").asText();
        if (left.isNumber() && right.isNumber()) {
            int comparison = Double.compare(left.asDouble(), right.asDouble());
            return switch (op) {
                case "eq" -> comparison == 0; case "ne" -> comparison != 0;
                case "gt" -> comparison > 0; case "gte" -> comparison >= 0;
                case "lt" -> comparison < 0; case "lte" -> comparison <= 0;
                default -> false;
            };
        }
        String a = left.asText(); String b = right.asText();
        return switch (op) {
            case "eq" -> a.equals(b); case "ne" -> !a.equals(b);
            default -> throw new OperationFailure("invalid_condition", 400, "大小比较只接受数字", null);
        };
    }

    private JsonNode resolve(JsonNode value, JsonNode input, ObjectNode state, ObjectNode scopedSteps) {
        if (value.isObject() && value.size() == 1 && value.has("ref")) {
            String[] segments = value.path("ref").asText().split("\\.");
            JsonNode node = switch (segments[0]) {
                case "input" -> input; case "state" -> state; case "steps" -> scopedSteps;
                default -> null;
            };
            for (int i = 1; i < segments.length && node != null; i++) node = node.get(segments[i]);
            if (node == null) throw new OperationFailure("unresolved_ref", 409, "引用不存在: " + value.path("ref").asText(), null);
            return node;
        }
        if (value.isObject() && value.size() == 1 && value.has("literal")) return value.path("literal");
        if (value.isObject()) {
            ObjectNode resolved = mapper.createObjectNode();
            value.fields().forEachRemaining(e -> resolved.set(e.getKey(), resolve(e.getValue(), input, state, scopedSteps)));
            return resolved;
        }
        if (value.isArray()) {
            var resolved = mapper.createArrayNode();
            value.forEach(v -> resolved.add(resolve(v, input, state, scopedSteps)));
            return resolved;
        }
        return value;
    }

    private static Map<String, Object> object(Map<String, Object> properties, String... required) {
        return Map.of("type", "object", "properties", properties, "required", List.of(required), "additionalProperties", false);
    }

    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema, boolean readOnly) {
        return Map.of("name", name, "description", description, "inputSchema", schema, "outputSchema", AgentToolTransport.outputSchema(),
                "annotations", Map.of("readOnlyHint", readOnly, "destructiveHint", !readOnly, "openWorldHint", false));
    }
}
