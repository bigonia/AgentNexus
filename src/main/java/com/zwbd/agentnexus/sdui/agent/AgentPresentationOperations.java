package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import jakarta.annotation.PreDestroy;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Bounded background work with caller-scoped retry keys and queryable results. */
@Service
public class AgentPresentationOperations {
    private final com.zwbd.agentnexus.security.AgentTokenService tokens;
    private final AgentOperationStore store;

    public AgentPresentationOperations(com.zwbd.agentnexus.security.AgentTokenService tokens, AgentOperationStore store) {
        this.tokens = tokens;
        this.store = store;
    }
    private final Map<String, Operation> entries = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), runnable -> {
                Thread thread = new Thread(runnable, "agent-presentation");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());

    public static final class Operation {
        final String id = UUID.randomUUID().toString();
        final String owner = GlobalContext.getUserId();
        final String client = TerminalSceneService.clientId();
        final String name;
        final String requestId;
        final Map<String, Object> arguments;
        final Runnable authorize;
        final long createdAt = System.currentTimeMillis();
        final CompletableFuture<Void> done = new CompletableFuture<>();
        volatile long finishedAt;
        volatile String state = "queued";
        volatile boolean cancelRequested;
        volatile Map<String, Object> result = Map.of();
        Operation(String name, String requestId, Map<String, Object> arguments, Runnable authorize) {
            this.name = name; this.requestId = requestId; this.arguments = arguments; this.authorize = authorize;
        }
        public void checkpoint() {
            if (cancelRequested) throw new Cancelled();
            authorize.run();
        }
        public void progress(String phase) { state = phase; }
    }
    private static class Cancelled extends RuntimeException { }

    public Map<String, Object> submit(String name, Map<String, Object> arguments, Function<Operation, Map<String, Object>> work) {
        return submit(name, arguments, () -> { }, work);
    }

    public Map<String, Object> submit(String name, Map<String, Object> arguments, Runnable admitted,
                                      Function<Operation, Map<String, Object>> work) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        Operation operation;
        synchronized (entries) {
            String requestId = (String) arguments.get("requestId");
            if (requestId != null) {
                var existing = entries.values().stream().filter(e -> e.owner.equals(GlobalContext.getUserId())
                        && requestId.equals(e.requestId)).findFirst();
                if (existing.isPresent()) {
                    var previous = existing.get();
                    if (!previous.name.equals(name) || !store.same(previous.arguments, arguments))
                        throw new IllegalArgumentException("requestId 已用于不同操作或参数");
                    return view(previous);
                }
            }
            if (requestId != null) {
                var saved = store.find(GlobalContext.getUserId(), requestId, true);
                if (saved != null) return previous(saved, name, arguments);
            }
            if (entries.size() >= 2048) throw new IllegalStateException("操作记录已满，请稍后重试");
            String owner = GlobalContext.getUserId();
            String client = TerminalSceneService.clientId();
            operation = new Operation(name, requestId, arguments, () -> {
                if (client.startsWith("agent:") && !tokens.isActive(client.substring(6), owner))
                    throw new IllegalStateException("用户或 Token 已失效，未继续执行");
            });
            var recovery = new LinkedHashMap<>(view(operation));
            recovery.put("ok", false);
            recovery.put("state", "unknown");
            recovery.put("finished", true);
            recovery.put("error", "execution_unconfirmed");
            recovery.put("reason", "执行进程不可用或请求由其他实例处理，无法确认设备执行结果；不会自动重放");
            recovery.put("nextAction", "核对设备状态并查询原 operationId；不要更换 requestId 重放");
            if (!store.reserve(operation.id, operation.owner, requestId, name, arguments, recovery)) {
                var saved = store.find(operation.owner, requestId, true);
                if (saved == null) throw new IllegalStateException("操作记录预留失败");
                return previous(saved, name, arguments);
            }
            try { admitted.run(); }
            catch (RuntimeException error) {
                operation.state = "failed";
                operation.finishedAt = System.currentTimeMillis();
                operation.result = Map.of("ok", false, "error", "operation_rejected", "reason", java.util.Objects.toString(error.getMessage(), "操作被拒绝"));
                store.finish(operation.id, view(operation));
                throw error;
            }
            entries.put(operation.id, operation);
            try {
                workers.execute(() -> {
                    var context = SecurityContextHolder.createEmptyContext();
                    context.setAuthentication(auth);
                    SecurityContextHolder.setContext(context);
                    GlobalContext.set(GlobalContext.KEY_USER_ID, operation.owner);
                    try {
                        operation.checkpoint();
                        operation.state = "running";
                        operation.result = work.apply(operation);
                        operation.state = Boolean.FALSE.equals(operation.result.get("ok"))
                                ? AgentOutcome.unknown(String.valueOf(operation.result.get("error")), operation.result) ? "unknown" : "failed" : "succeeded";
                    } catch (Cancelled e) {
                        operation.state = "cancelled";
                        operation.result = Map.of("ok", false, "reason", "已取消后续执行；已发送的内容不会自动撤回");
                    } catch (TerminalSceneService.SceneFailure e) {
                        operation.state = AgentOutcome.unknown(e.code, e.getMessage()) ? "unknown" : "failed";
                        operation.result = Map.of("ok", false, "error", e.code, "reason", e.getMessage());
                    } catch (IllegalArgumentException | IllegalStateException e) {
                        operation.state = AgentOutcome.unknown(null, e.getMessage()) ? "unknown" : "failed";
                        operation.result = Map.of("ok", false, "error", "operation_rejected", "reason", e.getMessage() == null ? "操作被拒绝" : e.getMessage());
                    } catch (RuntimeException e) {
                        org.slf4j.LoggerFactory.getLogger(getClass()).error("Agent operation failed: {}", operation.id, e);
                        operation.state = "failed";
                        operation.result = Map.of("ok", false, "error", "internal_error", "reason", "平台处理失败，请查询日志");
                    } finally {
                        operation.finishedAt = System.currentTimeMillis();
                        try { store.finish(operation.id, view(operation)); }
                        catch (RuntimeException persistenceFailure) {
                            org.slf4j.LoggerFactory.getLogger(getClass()).error("操作结果持久化失败: {}", operation.id, persistenceFailure);
                        }
                        operation.done.complete(null);
                        GlobalContext.clear();
                        SecurityContextHolder.clearContext();
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException e) {
                entries.remove(operation.id);
                operation.state = "failed";
                operation.finishedAt = System.currentTimeMillis();
                operation.result = Map.of("ok", false, "error", "queue_full", "reason", "操作队列已满，未执行");
                store.finish(operation.id, view(operation));
                throw new IllegalStateException("Agent 操作队列已满，请稍后重试");
            }
        }
        try { operation.done.get(250, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException ignored) { }
        return view(operation);
    }

    private Map<String, Object> previous(AgentOperationStore.Stored saved, String name, Map<String, Object> arguments) {
        if (!saved.name().equals(name) || !store.same(saved.arguments(), arguments))
            throw new IllegalArgumentException("requestId 已用于不同操作或参数");
        return new LinkedHashMap<>(saved.result());
    }

    public Map<String, Object> get(String id) {
        var local = entries.get(id);
        if (local != null && local.owner.equals(GlobalContext.getUserId())) return view(local);
        var saved = store.find(GlobalContext.getUserId(), id, false);
        if (saved == null) throw new IllegalArgumentException("操作不存在或不属于当前调用方");
        return new LinkedHashMap<>(saved.result());
    }

    public Map<String, Object> findRequest(String requestId) {
        var local = entries.values().stream().filter(e -> e.owner.equals(GlobalContext.getUserId())
                && requestId.equals(e.requestId)).findFirst();
        if (local.isPresent()) return view(local.get());
        var saved = store.find(GlobalContext.getUserId(), requestId, true);
        if (saved == null) throw new IllegalArgumentException("请求记录不存在或不属于当前调用方；不要据此推断设备未执行");
        return new LinkedHashMap<>(saved.result());
    }


    @org.springframework.transaction.event.TransactionalEventListener(fallbackExecution = true)
    public void tokenRevoked(com.zwbd.agentnexus.security.UserTokenRevokedEvent event) {
        entries.values().stream().filter(operation -> operation.client.equals("agent:" + event.tokenId()))
                .forEach(operation -> operation.cancelRequested = true);
    }

    @org.springframework.transaction.event.TransactionalEventListener
    public void deviceReleased(com.zwbd.agentnexus.sdui.device.contract.DeviceForgottenEvent event) {
        entries.values().stream().filter(operation -> event.deviceId().equals(operation.arguments.get("deviceId")))
                .forEach(operation -> operation.cancelRequested = true);
    }

    public Map<String, Object> cancel(String id) {
        if (!entries.containsKey(id)) {
            var result = get(id);
            boolean unknown = "unknown".equals(result.get("state"));
            result.put("cancellation", unknown ? "execution_unavailable" : "already_finished");
            if (unknown) result.put("reason", "原执行进程不可用，无法确认取消；请核对设备实际状态");
            return result;
        }
        var operation = require(id);
        if (!operation.done.isDone()) operation.cancelRequested = true;
        var result = view(operation);
        result.put("cancellation", operation.done.isDone() ? "already_finished" : "requested");
        result.put("reason", "取消只阻止尚未开始的后续步骤；已发送的展示、音频或共享同步不会被冒充为已停止");
        return result;
    }

    private Operation require(String id) {
        var operation = entries.get(id);
        if (operation == null || !operation.owner.equals(GlobalContext.getUserId())
               )
            throw new IllegalArgumentException("操作不存在、已过期或不属于当前调用方");
        return operation;
    }

    private Map<String, Object> view(Operation operation) {
        var result = new LinkedHashMap<String, Object>();
        result.put("ok", !java.util.Set.of("failed", "cancelled", "unknown").contains(operation.state));
        result.put("operationId", operation.id);
        result.put("operation", operation.name);
        if (operation.arguments.containsKey("creationId")) {
            result.put("creationId", operation.arguments.get("creationId"));
            result.put("contentSha256", operation.arguments.get("contentSha256"));
        }
        if (operation.requestId != null) result.put("requestId", operation.requestId);
        result.put("state", operation.state);
        result.put("finished", operation.finishedAt > 0);
        result.put("cancelRequested", operation.cancelRequested);
        result.put("result", operation.result);
        if (Boolean.FALSE.equals(operation.result.get("ok"))) {
            result.put("error", operation.result.getOrDefault("error", "operation_failed"));
            result.put("reason", operation.result.getOrDefault("reason", "操作未成功，请查看 result 的逐通道结果"));
        }
        result.put("nextAction", operation.finishedAt == 0 ? "调用 get_operation(operationId) 直到 finished=true；响应丢失时保留原 requestId 重试原工具"
                : "unknown".equals(operation.state) ? "查看 result 的逐通道回执并核对设备状态；勿更换 requestId 重放；本地素材音频可 get_playback/stop_playback"
                : "按 result 的 confirmation 和逐通道结果判断效果，播放结束需另查本地素材 get_playback");
        return result;
    }

    @Scheduled(fixedDelay = 60_000)
    public void purge() {
        long cutoff = System.currentTimeMillis() - 24 * 60 * 60_000L;
        entries.values().removeIf(e -> e.finishedAt > 0 && e.finishedAt < cutoff);
    }

    @PreDestroy
    public void close() { workers.shutdownNow(); }
}
