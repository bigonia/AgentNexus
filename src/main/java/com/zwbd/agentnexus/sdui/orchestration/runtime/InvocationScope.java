package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * 一次交互的值作用域（{@code invocation}）。
 *
 * <p>业务模型 §3：值的可见范围**只在本次交互内**，结束即释放；要跨次使用必须显式保存成业务状态。
 * 决策 R7 也确认本期**只有 {@code invocation} 一种作用域**，{@code session} 遇上报"不支持"。</p>
 *
 * <h2>为什么它必须跨续接保留，又必须能落库</h2>
 * <p>业务模型 §5.2：续接"**算同一次业务流程**，所以上下文跨续接保留——后面的步骤可以直接引用前面
 * 产生的值（如 {@code @capture.audio}）"。这带来一个硬要求：**续接不总是发生在同一个进程生命周期里**。
 * 设备可能在平台重启之后才上报，此时 {@code @capture.audio} 必须还在手里。因此本类是可序列化的
 * 纯数据（{@link #snapshot()} / {@link #restore}），运行时状态与落库形态是同一份东西。</p>
 *
 * <h2>引用名不带 {@code @}</h2>
 * <p>内部键就是 {@link ValueReference#name()}（如 {@code capture.audio}）。{@code @} 只是配置里的
 * 书写前缀，不是名字的一部分——两处都存会把同一份值存成两个键。</p>
 */
public final class InvocationScope {

    /** 本次交互的标识，用于日志与执行记录的关联。 */
    private final String invocationId;

    private final Map<String, Object> values = new LinkedHashMap<>();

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
        values.put(name.trim(), value);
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
        return name != null && values.containsKey(name.trim());
    }

    public synchronized boolean has(ValueReference reference) {
        return reference != null && has(reference.name());
    }

    public synchronized Optional<Object> get(String name) {
        if (name == null) {
            return Optional.empty();
        }
        String key = name.trim();
        return values.containsKey(key) ? Optional.ofNullable(values.get(key)) : Optional.empty();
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
        if (argument instanceof ValueArgument.Literal literal) {
            return literal.value();
        }
        return get(((ValueArgument.Reference) argument).ref().name()).orElse(null);
    }

    /** 引用名集合（不带 {@code @}）。 */
    public synchronized Set<String> names() {
        return new LinkedHashSet<>(values.keySet());
    }

    /** 结束即释放：本次交互的所有值一起丢弃。 */
    public synchronized void clear() {
        values.clear();
    }

    public synchronized int size() {
        return values.size();
    }

    /** 落库 / 跨重启形态：只是一份纯数据。 */
    public synchronized Map<String, Object> snapshot() {
        return new LinkedHashMap<>(values);
    }

    /** 由落库形态恢复——平台重启后接着处理同一次业务流程靠它。 */
    public static InvocationScope restore(String invocationId, Map<String, Object> snapshot) {
        InvocationScope scope = new InvocationScope(invocationId);
        scope.putAll(snapshot);
        return scope;
    }
}
