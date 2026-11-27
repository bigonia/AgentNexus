package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** 本次执行的产物访问入口；同一次录音续接可跨进程恢复。 */
public final class InvocationScope {

    /** 本次交互的标识，用于日志与执行记录的关联。 */
    private final String invocationId;

    private final Map<String, Object> values = new LinkedHashMap<>();
    private BusinessResourceStore shared;
    private String deploymentId;

    public static InvocationScope shared(String invocationId, String deploymentId, BusinessResourceStore store) {
        InvocationScope scope = new InvocationScope(invocationId);
        scope.shared = store;
        scope.deploymentId = deploymentId + "/" + scope.invocationId();
        return scope;
    }

    public InvocationScope() {
        this(UUID.randomUUID().toString().replace("-", ""));
    }

    public InvocationScope(String invocationId) {
        this.invocationId = invocationId == null || invocationId.isBlank()
                ? UUID.randomUUID().toString().replace("-", "")
                : invocationId;
    }

    public String invocationId() {
        return invocationId;
    }

    /** 写入一个值。{@code name} 不带 {@code @}。 */
    public synchronized void put(String name, Object value) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("值名不能为空");
        }
        if (shared != null) shared.put(deploymentId, name.trim(), value);
        else if (value == null) values.remove(name.trim());
        else values.put(name.trim(), value);
    }

    public synchronized void put(ValueReference reference, Object value) {
        put(reference.name(), value);
    }

    public synchronized void putAll(Map<String, Object> batch) {
        if (batch == null) {
            return;
        }
        batch.forEach(this::put);
    }

    /** 是否已有该值——M4 的"产出位置"校验在运行期对应这个判断。 */
    public synchronized boolean has(String name) {
        return name != null && snapshot().containsKey(name.trim());
    }

    public synchronized boolean has(ValueReference reference) {
        return reference != null && has(reference.name());
    }

    public synchronized Optional<Object> get(String name) {
        if (name == null) {
            return Optional.empty();
        }
        String key = name.trim();
        return Optional.ofNullable(snapshot().get(key));
    }

    /**
     * 解析一个实参：引用去作用域里取，字面量原样返回。
     *
     * @return 引用取不到时返回 {@code null}——**不兜底成空串**。旧实现在这里静默返回 {@code ""}
     *         （历史解析器会静默返回空串），于是"引用写错"表现为
     *         "用起来不对劲"而不是一条失败。新实现让调用方有机会如实失败。
     */
    public Object resolve(ValueArgument argument) {
        if (argument == null) {
            return null;
        }
        if (argument instanceof ValueArgument.Catalog catalog) {
            if (catalog.metadata()) return catalog.metadataValue();
            throw new IllegalArgumentException("素材内容只能用于播放音频或显示图片");
        }
        if (argument instanceof ValueArgument.Literal literal) {
            return literal.value();
        }
        return get(((ValueArgument.Reference) argument).ref().name()).orElse(null);
    }

    /** 引用名集合（不带 {@code @}）。 */
    public synchronized Set<String> names() {
        return new LinkedHashSet<>(snapshot().keySet());
    }

    /** 执行结束即释放产物；挂起的执行不会调用此方法。 */
    public synchronized void clear() {
        if (shared != null) shared.delete(deploymentId);
        values.clear();
    }

    public synchronized int size() {
        return snapshot().size();
    }

    /** 落库 / 跨重启形态：只是一份纯数据。 */
    public synchronized Map<String, Object> snapshot() {
        return shared == null ? new LinkedHashMap<>(values) : shared.snapshot(deploymentId);
    }

    /** 由落库形态恢复——平台重启后接着处理同一次业务流程靠它。 */
    public static InvocationScope restore(String invocationId, Map<String, Object> snapshot) {
        InvocationScope scope = new InvocationScope(invocationId);
        scope.putAll(snapshot);
        return scope;
    }
}
