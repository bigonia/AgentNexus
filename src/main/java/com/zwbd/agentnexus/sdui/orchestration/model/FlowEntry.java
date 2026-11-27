package com.zwbd.agentnexus.sdui.orchestration.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 环节的入口：{@code flows[].entry}。
 *
 * <p>触发器在配置里**非常薄**，只有"名称 + 交给环节的值"两样（业务模型 §3）；
 * 设备触发器额外带"挂在哪个界面 + 哪个交互点"。token 签发、鉴权、方法名映射、路由、幂等、
 * 激活环节、把值绑定进界面——全部是平台功能，**一个字都不进配置**。</p>
 *
 * <p>初始化使用显式 initialization 入口；无入口草稿不会自动执行。</p>
 *
 * <h2>values 为什么是"写下的原始类型名"而不是 ValueType</h2>
 * <p>编解码必须无损往返（{@code BusinessDefinitionCodec} 的契约）：类型名写错
 * （如 {@code "voiceprint"}）的定义也要能保存——保存不拦，部署前的校验才拦（M4）。
 * 若在这里就解析成 {@link ValueType}，未知名会变成 {@code null}，原始名字丢失，
 * 往返一次后配置就被悄悄改写了。解析推迟到 {@link #valueTypes()}，
 * 未知名在那里解析为 {@code null}，由校验器报出是哪一格写错了。</p>
 *
 * @param kind        触发器类型
 * @param ui          仅 {@link TriggerKind#DEVICE}：触发器挂在哪个界面（决定规则进哪个 scene）
 * @param interaction 仅 {@link TriggerKind#DEVICE}：哪个交互点（按键这类**本地信号，没有值**）
 * @param name        仅 {@link TriggerKind#EXTERNAL}：对外方法名，也是路由键的一半
 * @param values      仅 {@link TriggerKind#EXTERNAL}：交给环节的值，值名 → **写下的原始类型名**
 */
public record FlowEntry(TriggerKind kind,
                        String ui,
                        String interaction,
                        String name,
                        Map<String, String> values,
                        Map<String, String> valueDescriptions) {

    public FlowEntry {
        kind = kind == null ? TriggerKind.DEVICE : kind;
        // 不用 Map.copyOf：值是"用户写下的原始字符串"，可能有空串（如 " "），如实保留
        values = values == null || values.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        valueDescriptions = valueDescriptions == null || valueDescriptions.isEmpty()
                ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(valueDescriptions));
    }

    /** 设备触发器：挂在一个界面的某个交互点上，没有值。 */
    public static FlowEntry device(String ui, String interaction) {
        return new FlowEntry(TriggerKind.DEVICE, ui, interaction, null, Map.of(), Map.of());
    }

    /** 外部触发器：一个对外方法名 + 调用方交给环节的值。 */
    public static FlowEntry external(String name, Map<String, String> values) {
        return new FlowEntry(TriggerKind.EXTERNAL, null, null, name, values, Map.of());
    }

    public static FlowEntry external(String name, Map<String, String> values, Map<String, String> descriptions) {
        return new FlowEntry(TriggerKind.EXTERNAL, null, null, name, values, descriptions);
    }

    /** 显式初始化入口，不需要页面或输入值。 */
    public static FlowEntry initialization() {
        return new FlowEntry(TriggerKind.INITIALIZATION, null, null, null, Map.of(), Map.of());
    }

    public boolean isInitialization() {
        return kind == TriggerKind.INITIALIZATION;
    }

    public boolean isDevice() {
        return kind == TriggerKind.DEVICE;
    }

    public boolean isExternal() {
        return kind == TriggerKind.EXTERNAL;
    }

    /**
     * 解析后的值契约：值名 → {@link ValueType}。
     *
     * <p>**未知名解析为 {@code null} 而不是兜底成 TEXT**：契约名写错必须能被 M4 报出来，
     * 静默兜底会让"类型不符"变成"用起来不对劲"。</p>
     */
    public Map<String, ValueType> valueTypes() {
        Map<String, ValueType> resolved = new LinkedHashMap<>();
        values.forEach((valueName, raw) -> resolved.put(valueName, ValueType.fromId(raw)));
        return Collections.unmodifiableMap(resolved);
    }

    /**
     * 外部触发器交给环节的值的引用名。
     *
     * <p>引用名是 {@code <环节key>.<值名>}（如环节 {@code peer.say} 的值 {@code value}
     * 写作 {@code @peer.say.value}），因此必须带上环节 key 才能算出来。</p>
     */
    public static ValueReference valueReference(String flowKey, String valueName) {
        return ValueReference.of(flowKey + "." + valueName);
    }

    /** 本入口所有值的引用名：引用名 → 契约类型（未知名为 null）。供 M4 建名字空间。 */
    public Map<String, ValueType> valueReferences(String flowKey) {
        Map<String, ValueType> references = new LinkedHashMap<>();
        valueTypes().forEach((valueName, type) ->
                references.put(valueReference(flowKey, valueName).name(), type));
        return references;
    }
}
