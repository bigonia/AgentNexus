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
import java.util.Set;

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

    private com.zwbd.agentnexus.sdui.v2.display.LocalPageService localPages;
    private com.zwbd.agentnexus.sdui.app.installation.AppTerminalCompiler terminalCompiler;
    private com.zwbd.agentnexus.sdui.app.definition.AppSchema schemas;
    private com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor deviceTasks;
    private com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenants;
    private com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry connections;
    private com.zwbd.agentnexus.sdui.app.external.AppExternalStore external;
    private com.zwbd.agentnexus.sdui.app.artifact.AppArtifactService artifacts;
    @org.springframework.beans.factory.annotation.Autowired
    public void setArtifacts(com.zwbd.agentnexus.sdui.app.artifact.AppArtifactService artifacts) { this.artifacts = artifacts; }
    private com.zwbd.agentnexus.security.AgentTokenService userTokens;
    @org.springframework.beans.factory.annotation.Autowired
    public void setUserTokens(com.zwbd.agentnexus.security.AgentTokenService userTokens) { this.userTokens = userTokens; }
    private final ThreadLocal<JsonNode> invocationContext = new ThreadLocal<>();
    @org.springframework.beans.factory.annotation.Autowired
    public void setExternal(com.zwbd.agentnexus.sdui.app.external.AppExternalStore external) { this.external = external; }
    @org.springframework.beans.factory.annotation.Autowired
    public void setConnections(com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry connections) { this.connections = connections; }
    @org.springframework.beans.factory.annotation.Autowired
    public void setDeviceTasks(com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor deviceTasks,
                               com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenants) {
        this.deviceTasks = deviceTasks; this.tenants = tenants;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setTerminalServices(com.zwbd.agentnexus.sdui.v2.display.LocalPageService localPages,
                                    com.zwbd.agentnexus.sdui.app.installation.AppTerminalCompiler terminalCompiler,
                                    com.zwbd.agentnexus.sdui.app.definition.AppSchema schemas) {
        this.localPages = localPages; this.terminalCompiler = terminalCompiler; this.schemas = schemas;
    }

    private static final Map<String, Object> ID = Map.of("type", "string", "minLength", 1, "maxLength", 128);
    private static final int MAX_DEPTH = 8;
    private static final int MAX_EXECUTED_STEPS = 256;

    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void recoverInterruptedRuns() { runs.interruptInFlight(); }

    public List<Map<String, Object>> readTools() {
        return List.of(tool("app_runs", "分页查询统一安装的运行摘要，包括按钮、菜单及外部入口产生的运行；按runId读取详情。",
                        object(Map.of("installationId", ID, "offset", Map.of("type", "integer", "minimum", 0, "maximum", 100000)), "installationId"), true),
                tool("app_run", "按 runId 查询统一业务的运行：状态、结果与错误；等待处理器时返回 taskId 与 result_ready。", object(Map.of("runId", ID), "runId"), true));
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
            case "app_runs" -> runs((String) args.get("installationId"), ((Number) args.getOrDefault("offset", 0)).intValue());
            case "app_cancel" -> cancel((String) args.get("runId"));
            case "app_resume" -> resume((String) args.get("runId"));
            default -> throw new IllegalArgumentException("未知统一业务运行操作");
        };
    }

    public Map<String, Object> invoke(String installationId, String operation, JsonNode input) {
        return enqueue(installationId, operation, input, mapper.createObjectNode());
    }

    public Map<String, Object> entry(String installationId, String entryId, JsonNode event, int offset,
                                     String sourceDevice, Map<String, Object> expected) {
        var installation = installations.get(GlobalContext.getUserId(), installationId);
        var definition = definitions.get(installation.appId(), installation.revision()).definition();
        JsonNode entry = definition.path("entries").path(entryId);
        if (entry.isMissingNode()) throw new OperationFailure("unknown_entry", 400, "入口不存在", null);
        JsonNode mapped = entryInput(entry.path("with"), event);
        ObjectNode context = mapper.createObjectNode();
        context.put("offset", offset);
        if (sourceDevice != null && expected != null) {
            context.put("sourceDevice", sourceDevice); context.set("expected", mapper.valueToTree(expected));
            context.put("sourceGeneration", connections.currentGeneration(sourceDevice));
        }
        return enqueue(installationId, entry.path("operation").asText(), mapped, context);
    }

    public record ExternalPlan(String operation, JsonNode input) { }

    public ExternalPlan externalPlan(String installationId, String entryId, JsonNode input) {
        var installation = installations.get(GlobalContext.getUserId(), installationId);
        var definition = definitions.get(installation.appId(), installation.revision()).definition();
        var entry = definition.path("entries").path(entryId);
        if (!"external".equals(entry.path("type").asText()))
            throw new OperationFailure("entry_not_exported", 403, "仅允许调用声明的 external 入口", null);
        String operation = entry.path("operation").asText();
        var signature = definition.path("operations").path(operation);
        schemas.value(input, signature.has("inputSchema") ? signature.path("inputSchema") : schemas.object(), Map.of(), "/input", false);
        JsonNode mapped = mapEntry(entry.path("with"), input, "input");
        validateInvocation(installationId, operation, mapped);
        return new ExternalPlan(operation, mapped);
    }

    public boolean enqueuePrepared(String owner, String runId) {
        var run = runs.get(owner, runId);
        try { if (artifacts != null) artifacts.retainAudioReferences(owner, run.input(), "run:" + runId); }
        catch (RuntimeException failure) {
            runs.finish(owner, runId, "failed", null, failure.getMessage());
            if (artifacts != null) artifacts.releaseHolder(owner, "run:" + runId);
            return false;
        }
        boolean accepted = queue.enqueue(run.installationId(), "app:" + run.operation(), () -> executeRun(owner, runId));
        if (!accepted) {
            runs.finish(owner, runId, "failed", null, "queue_full");
            if (artifacts != null) artifacts.releaseHolder(owner, "run:" + runId);
        }
        return accepted;
    }

    private JsonNode entryInput(JsonNode value, JsonNode event) { return mapEntry(value, event, "event"); }

    private JsonNode mapEntry(JsonNode value, JsonNode event, String prefix) {
        if (value.isObject() && value.size() == 1 && value.has("ref")) {
            String ref = value.path("ref").asText();
            if (!ref.startsWith(prefix + ".")) throw new OperationFailure("invalid_entry_ref", 400, "入口引用来源无效", null);
            JsonNode result = event;
            for (String segment : ref.substring(prefix.length() + 1).split("\\.")) result = result.path(segment);
            if (result.isMissingNode()) throw new OperationFailure("unresolved_ref", 400, "入口事件字段不存在", null);
            return result;
        }
        if (value.isObject() && value.size() == 1 && value.has("literal")) return value.path("literal");
        if (value.isObject()) {
            ObjectNode mapped = mapper.createObjectNode();
            value.fields().forEachRemaining(e -> mapped.set(e.getKey(), mapEntry(e.getValue(), event, prefix)));
            return mapped;
        }
        if (value.isArray()) {
            var mapped = mapper.createArrayNode(); value.forEach(v -> mapped.add(mapEntry(v, event, prefix))); return mapped;
        }
        return value;
    }

    private Map<String, Object> enqueue(String installationId, String operation, JsonNode input, ObjectNode context) {
        String userId = GlobalContext.getUserId();
        validateInvocation(installationId, operation, input);
        context.put("managementClient", com.zwbd.agentnexus.sdui.scene.TerminalSceneService.clientId());
        var run = runs.create(userId, installationId, operation, input);
        runs.context(userId, run.id(), context);
        try { if (artifacts != null) artifacts.retainAudioReferences(userId, input, "run:" + run.id()); }
        catch (RuntimeException failure) {
            runs.finish(userId, run.id(), "failed", null, failure.getMessage());
            if (artifacts != null) artifacts.releaseHolder(userId, "run:" + run.id());
            throw failure;
        }
        boolean accepted = queue.enqueue(installationId, "app:" + operation, () -> executeRun(userId, run.id()));
        if (!accepted) {
            runs.finish(userId, run.id(), "failed", null, "queue_full");
            if (artifacts != null) artifacts.releaseHolder(userId, "run:" + run.id());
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

    public void validateInvocation(String installationId, String operation, JsonNode input) {
        String userId = GlobalContext.getUserId();
        var installation = installations.get(userId, installationId);
        if (!"installed".equals(installation.status())) throw new OperationFailure("not_installed", 409, "安装已卸载", null);
        if (!installation.enabled()) throw new OperationFailure("disabled", 409, "安装已禁用，请先 app_control(action=enable)", null);
        var definition = definitions.get(installation.appId(), installation.revision()).definition();
        if (!definition.path("operations").has(operation)) throw new OperationFailure("unknown_operation", 400, "安装未声明操作 " + operation, null);

        requireEnabled(installation);
        if (installations.devices(installationId).stream().anyMatch(d -> !"ready".equals(d.status())))
            throw new OperationFailure("installation_not_ready", 409, "安装含未就绪设备，请重新安装或启用", null);
        if (schemas != null) schemas.value(input, definition.path("operations").path(operation).has("inputSchema")
                ? definition.path("operations").path(operation).path("inputSchema") : schemas.object(), Map.of(), "/input", false);
        if (artifacts != null) artifacts.validateAudioReferences(userId, input);
    }

    /** 在安装串行跑道上执行一次已排队运行；user 上下文显式传入，不依赖调用线程的 ThreadLocal。 */
    void executeRun(String userId, String runId) {
        var run = runs.get(userId, runId);
        if (!runs.start(userId, runId)) return; // 已取消或终态：不执行
        GlobalContext.set(GlobalContext.KEY_USER_ID, userId);
        try {
            var installation = installations.get(userId, run.installationId());
            requireEnabled(installation);
            var definition = definitions.get(installation.appId(), installation.revision()).definition();
            var runtime = new Runtime(definition, installations.roleBindings(installation),
                    (ObjectNode) installation.state().deepCopy(), userId, runId, installation.id());
            JsonNode context = runtime.executionContext;
            JsonNode operation = definition.path("operations").path(run.operation());
            ObjectNode outputs = mapper.createObjectNode();
            int offset = context == null ? 0 : context.path("offset").asInt();
            for (int i = 0; i < offset; i++) outputs.set(operation.path("steps").path(i).path("id").asText(), mapper.createObjectNode());
            JsonNode result;
            try {
                result = withContext(context, () -> {
                    requireEnabled(installation);
                    executeSteps(run.operation(), operation.path("steps"), run.input(), runtime.state, outputs, runtime, 0, offset);
                    return operationOutput(operation, run.input(), runtime.state, outputs);
                });
            } finally { if (context != null) runs.context(userId, runId, context); }
            runs.finish(userId, runId, "succeeded", result, null);
        } catch (WaitingProcessor wait) {
            runs.finish(userId, runId, "waiting_processor", mapper.valueToTree(Map.of("taskId", wait.taskId)), null);
        } catch (OperationFailure failure) {
            runs.finish(userId, runId, "failed", null, failure.getMessage());
        } catch (RuntimeException failure) {
            runs.finish(userId, runId, "failed", null, String.valueOf(failure.getMessage()));
        } finally {
            try { if (artifacts != null && !"waiting_processor".equals(runs.get(userId, runId).status())) artifacts.releaseHolder(userId, "run:" + runId); }
            finally { GlobalContext.clear(); }
        }
    }

    private Map<String, Object> runs(String installationId, int offset) {
        if (offset < 0 || offset > 100000) throw new IllegalArgumentException("offset范围为0至100000");
        String owner = GlobalContext.getUserId(); installations.get(owner, installationId);
        var rows = runs.list(owner, installationId, offset);
        Map<String, Object> result = new LinkedHashMap<>(); result.put("runs", rows.stream().limit(20).toList());
        if (rows.size() > 20) result.put("nextOffset", offset + 20); return result;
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
        result.put("terminal", !Set.of("queued", "running", "waiting_processor").contains(run.status()));
        result.put("nextAction", "running".equals(run.status()) ? "稍后再次 app_run 查询" : "读取 result 与 error");
        return result;
    }

    private Map<String, Object> cancel(String runId) {
        String userId = GlobalContext.getUserId();
        var run = runs.get(userId, runId);
        if (runs.cancelQueued(userId, runId)) {
            if (artifacts != null) artifacts.releaseHolder(userId, "run:" + runId);
            return Map.of("ok", true, "runId", runId, "status", "cancelled", "nextAction", "运行已取消，不再执行");
        }
        throw new OperationFailure("not_cancellable", 409, "运行状态为 " + run.status() + "，仅排队中的运行可取消", null);
    }

    private Map<String, Object> resume(String runId) {
        String userId = GlobalContext.getUserId();
        var checkpoint = checkpoints.get(userId, runId);
        if (!"ready".equals(checkpoint.state())) throw new OperationFailure("not_ready", 409, "处理结果尚未就绪或已续接", null);
        requireEnabled(installations.get(userId, checkpoint.installationId()));
        boolean accepted = queue.enqueue(checkpoint.installationId(), "app:resume", () -> {
            if (!checkpoints.markResuming(userId, runId)) return;
            if (!runs.resume(userId, runId)) { checkpoints.markFinished(userId, runId); return; }
            resumeRun(userId, runId);
        });
        if (!accepted) throw new OperationFailure("queue_full", 429, "续接队列已满，检查点保留，可稍后重试", null);
        return Map.of("ok", true, "runId", runId, "status", "queued", "nextAction", "续接已入队，使用 app_run(runId) 查询");
    }

    /** 从检查点恢复：把处理器输出写入 steps.<stepId>，继续执行剩余顶层步骤。 */
    void resumeRun(String userId, String runId) {
        GlobalContext.set(GlobalContext.KEY_USER_ID, userId);
        try {
            var checkpoint = checkpoints.get(userId, runId);
            var run = runs.get(userId, runId);
            var installation = installations.get(userId, run.installationId());
            requireEnabled(installation);
            var definition = definitions.get(installation.appId(), installation.revision()).definition();
            var task = processing.task(checkpoint.taskId(), userId);
            if (!"completed".equals(task.state())) throw new OperationFailure("processor_failed", 409, "处理任务未完成: " + task.state(), null);
            JsonNode input = checkpoint.context().path("input");
            ObjectNode state = (ObjectNode) installation.state().deepCopy();
            ObjectNode steps = (ObjectNode) checkpoint.context().path("steps").deepCopy();
            if (artifacts != null) artifacts.retainAudioReferences(userId, task.output(), "run:" + runId);
            steps.set(checkpoint.stepId(), task.output());
            var runtime = new Runtime(definition, installations.roleBindings(installation), state, userId, runId, installation.id());
            var operation = definition.path("operations").path(checkpoint.operation());
            JsonNode executionContext = runtime.executionContext;
            try {
                withContext(executionContext, () -> {
                    requireEnabled(installation);
                    executeSteps(checkpoint.operation(), operation.path("steps"), input, state, steps, runtime, 0, checkpoint.stepIndex() + 1);
                    return null;
                });
            } finally { if (executionContext != null) runs.context(userId, runId, executionContext); }
            JsonNode result = operationOutput(operation, input, state, steps);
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
            try { if (artifacts != null && !"waiting_processor".equals(runs.get(userId, runId).status())) artifacts.releaseHolder(userId, "run:" + runId); }
            finally { GlobalContext.clear(); }
        }
    }

    private void requireEnabled(AppInstallationStore.Installation installation) {
        if (!installation.enabled() || !"installed".equals(installation.status()))
            throw new OperationFailure("installation_inactive", 409, "安装已禁用或卸载，运行已停止", null);
        if (!installations.runtimeReady(installation.id())) throw new OperationFailure("installation_not_ready", 409, "安装预检或终端确认尚未完成", null);
        if (!installations.ownerEnabled(GlobalContext.getUserId())) throw new OperationFailure("user_disabled", 403, "账号已停用，运行已停止", null);
        authorizeContext(GlobalContext.getUserId(), installation.id(), invocationContext.get());
        if (localPages != null) for (String device : installations.roleBindings(installation).values()) {
            Map<String, Object> expected = localPages.currentExpected(device);
            if (expected != null) localPages.front(device).ifPresent(front -> {
                if (!front.sessionId().equals(expected.get("session_id")) || !front.revision().equals(expected.get("revision"))
                        || front.frontSeq() > ((Number) expected.get("front_seq")).longValue())
                    throw new OperationFailure("stale_front", 409, "触发页面已变化，停止旧入口的后续动作", null);
            });
        }
    }

    private <T> T withContext(JsonNode context, java.util.function.Supplier<T> action) {
        JsonNode previous = invocationContext.get();
        if (context == null) invocationContext.remove(); else invocationContext.set(context);
        try { return withFrontContext(context, action); }
        finally { if (previous == null) invocationContext.remove(); else invocationContext.set(previous); }
    }

    private <T> T withFrontContext(JsonNode context, java.util.function.Supplier<T> action) {
        if (localPages == null || context == null || !context.has("sourceDevice")) return action.get();
        if (!connections.isCurrent(context.path("sourceDevice").asText(), context.path("sourceGeneration").asLong()))
            throw new OperationFailure("stale_connection", 409, "触发连接已变化，运行不再续接", null);
        Map<String, Object> expected = new java.util.concurrent.ConcurrentHashMap<>(mapper.convertValue(context.path("expected"), Map.class));
        try { return localPages.withExpected(context.path("sourceDevice").asText(), expected, action); }
        finally { ((ObjectNode) context).set("expected", mapper.valueToTree(expected)); }
    }

    // ── 解释器 ────────────────────────────────────────────────────────────────

    private final class Runtime {
        final JsonNode definition;
        final Map<String, String> roleBindings;
        final ObjectNode state;
        final String userId;
        final String runId;
        final String installationId;
        final JsonNode executionContext;
        int executed;
        Runtime(JsonNode definition, Map<String, String> roleBindings, ObjectNode state,
                String userId, String runId, String installationId) {
            this.definition = definition; this.roleBindings = roleBindings; this.state = state;
            this.userId = userId; this.runId = runId; this.installationId = installationId;
            this.executionContext = runs.context(userId, runId);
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
        return operationOutput(operation, input, runtime.state, steps);
    }

    private JsonNode operationOutput(JsonNode operation, JsonNode input, ObjectNode state, ObjectNode steps) {
        JsonNode result = operation.has("return") ? resolve(operation.path("return"), input, state, steps) : mapper.createObjectNode();
        if (schemas != null) schemas.value(result, operation.has("outputSchema") ? operation.path("outputSchema") : schemas.object(), Map.of(), "/output", false);
        return result;
    }

    private void executeSteps(String operationName, JsonNode steps, JsonNode input, ObjectNode state,
                              ObjectNode scopedSteps, Runtime runtime, int depth, int startIndex) {
        for (int i = startIndex; i < steps.size(); i++) {
            checkpoint(runtime);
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
                    if (schemas != null) {
                        var processor = processing.processor(step.path("processorId").asText(), step.path("processorRevision").asInt());
                        schemas.value(processorInput, processor.inputSchema(), Map.of(), "/processor/input", false);
                    }
                    ObjectNode context = mapper.createObjectNode();
                    context.set("input", input);
                    context.set("state", state);
                    context.set("steps", scopedSteps);
                    String taskId = processing.suspendApp(runtime.userId, runtime.runId, runtime.installationId, operationName,
                            step.path("processorId").asText(), step.path("processorRevision").asInt(), id, i, processorInput, context,
                            step.path("timeoutSeconds").asInt());
                    throw new WaitingProcessor(taskId);
                }
                case "state.set" -> {
                    String key = step.path("key").asText();
                    JsonNode value = resolve(step.path("value"), input, state, scopedSteps);
                    if (schemas != null) schemas.value(value, runtime.definition.path("stateSchema").path("properties").path(key), Map.of(), "/state/" + key, false);
                    state.set(key, value);
                    if (artifacts == null) installations.setState(runtime.installationId, state);
                    else artifacts.writeState(runtime.userId, runtime.installationId, state, () -> installations.setState(runtime.installationId, state));
                }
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
            if (localPages != null && terminalCompiler.nativePage(view)) {
                String installedId = com.zwbd.agentnexus.sdui.app.installation.AppTerminalCompiler.pageId(runtime.installationId, pageId);
                String device = deviceOf(runtime, view.path("role").asText());
                var page = localPages.page(device, installedId).orElseThrow(() -> new OperationFailure("page_not_installed", 409, "页面尚未安装", null));
                Map<String, Object> body = terminalCompiler.body(runtime.definition, pageId);
                if (with.has("fields")) with.path("fields").fields().forEachRemaining(e -> body.put(e.getKey(), mapper.convertValue(resolve(e.getValue(), input, state, scopedSteps), Object.class)));
                Map<String, Object> expected = localPages.currentExpected(device);
                var sent = deviceTasks.submit(device, "app:page", () -> tenants.callWith(device, () -> {
                    if (!runtime.userId.equals(GlobalContext.getUserId())) throw new OperationFailure("device_not_found", 403, "设备归属已变化", null);
                    checkpoint(runtime);
                    return localPages.withExpected(device, expected, () -> {
                        if (com.zwbd.agentnexus.sdui.v2.business.LocalPageLayout.valuesFor(page, body) == null)
                            throw new OperationFailure("page_structure_changed", 400, "页面结构变化需要重新安装", null);
                        return localPages.display(device, page, body).join();
                    });
                })).join();
                if (!sent.ok()) throw new OperationFailure("page_failed", 409, sent.error(), null);
                scopedSteps.set(id, mapper.createObjectNode()); return;
            }
            ObjectNode fields = ((ObjectNode) view.path("fields").deepCopy());
            if (with.has("fields")) with.path("fields").fields().forEachRemaining(e -> fields.set(e.getKey(), resolve(e.getValue(), input, state, scopedSteps)));
            Map<String, Object> page = new LinkedHashMap<>(Map.of("sectionType", type, "fields", mapper.convertValue(fields, Map.class)));
            if (!type.startsWith("custom.") && !type.equals("status_section")) {
                page.put("pageId", pageId);
                if (view.has("backPageId")) page.put("backPageId", view.path("backPageId").asText());
            }
            boolean hasRules = false;
            for (JsonNode entry : runtime.definition.path("entries")) if (Set.of("button", "menu").contains(entry.path("type").asText())
                    && pageId.equals(entry.path("view").asText())) hasRules = true;
            String scene = hasRules ? com.zwbd.agentnexus.sdui.app.installation.AppTerminalCompiler.sceneId(runtime.installationId, pageId) : null;
            var sent = actions.execute("display.section", deviceOf(runtime, view.path("role").asText()), page, scene, () -> checkpoint(runtime));
            if (!sent.ok()) throw new OperationFailure("action_failed", 409, sent.error(), sent.detail());
            scopedSteps.set(id, mapper.createObjectNode());
            return;
        }
        String role = step.has("role") && !step.path("role").asText().isBlank() ? step.path("role").asText() : null;
        String device = role == null ? null : deviceOf(runtime, role);
        Map<String, Object> args = mapper.convertValue(resolve(with, input, state, scopedSteps), Map.class);
        if (call.equals("audio.transcribe") && artifacts != null) {
            JsonNode reference = mapper.valueToTree(args.get("audio"));
            artifacts.requireTypedReference(runtime.userId, reference, "audio");
            args.put("audio", artifacts.content(runtime.userId, reference.path("artifactId").asText()));
        }
        var result = actions.execute(call, device, args, null, () -> checkpoint(runtime));
        if (!result.ok()) throw new OperationFailure("action_failed", 409, String.valueOf(result.error()), result.detail());
        Map<String, Object> outputs = new LinkedHashMap<>(result.outputs() == null ? Map.of() : result.outputs());
        if (call.equals("audio.record") && artifacts != null && outputs.containsKey("audio")) {
            Object raw = outputs.get("audio");
            var audio = raw instanceof com.zwbd.agentnexus.sdui.orchestration.runtime.RecordingProduct product ? product.audio()
                    : raw instanceof com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.AudioPayload payload ? payload
                    : raw instanceof com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.CapturedAudio captured ? captured.payload() : null;
            if (audio == null || audio.isEmpty()) throw new OperationFailure("audio_missing", 409, "录音未产生PCM音频", null);
            String mime = "audio/pcm;rate=" + audio.sampleRate() + ";channels=" + audio.channels() + ";bits=" + audio.bitsPerSample();
            var saved = artifacts.upload(runtime.userId, "audio", mime, audio.pcm());
            outputs.put("audio", Map.of("type", "audio", "artifactId", saved.get("artifactId")));
        }
        JsonNode persisted = mapper.valueToTree(outputs);
        if (artifacts != null) artifacts.retainAudioReferences(runtime.userId, persisted, "run:" + runtime.runId);
        scopedSteps.set(id, persisted);
    }

    private void authorizeContext(String owner, String installationId, JsonNode context) {
        if (context == null) return;
        if (context.has("externalGrantId")) external.requireActive(owner, installationId, context.path("externalGrantId").asText());
        String client = context.path("managementClient").asText();
        if (client.startsWith("agent:") && !userTokens.isActive(client.substring(6), owner))
            throw new OperationFailure("credential_revoked", 401, "Agent凭据已撤销，停止后续动作", null);
    }

    private void checkpoint(Runtime runtime) {
        JsonNode context = runtime.executionContext;
        authorizeContext(runtime.userId, runtime.installationId, context);
        if (context != null && context.has("sourceDevice") && !connections.isCurrent(context.path("sourceDevice").asText(), context.path("sourceGeneration").asLong()))
            throw new OperationFailure("stale_connection", 409, "触发连接已变化，运行不再续接", null);
        requireEnabled(installations.get(runtime.userId, runtime.installationId));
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
        return switch (op) {
            case "eq" -> left.equals(right); case "ne" -> !left.equals(right);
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
