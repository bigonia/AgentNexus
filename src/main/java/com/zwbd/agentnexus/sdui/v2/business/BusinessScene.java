package com.zwbd.agentnexus.sdui.v2.business;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一个「规则组」（终端接入指南 §5.1 的 scene）。
 *
 * <p>场景是终端本地交互的最小激活单位：它不单独激活，而是随一次主视图下发（`display.section.set`
 * / `display.image.begin` / `display.canvas.open` 携带 {@code scene_id}）**原子生效**。因此
 * "哪些按键在什么界面上做什么"这件事必须在同一个 scene 里表达 —— 拆成两份配置就会出现
 * "界面已经切过去了，按键还没生效"的中间态。</p>
 *
 * <p>终端限制（指南 §5.1）：最多 8 个 scene；每个 scene 最多 16 个 binding；
 * {@code id} 为 1～31 bytes 且不能重复；同一 scene 内 {@code trigger} 不能重复。</p>
 *
 * @param id       规则组 id，随 {@code scene_id} 下发给终端；1～31 bytes
 * @param name     平台侧可读标签，**不下发**（终端 wire 只有 {@code id} 与 {@code bindings}）
 * @param bindings 该规则组内的绑定，按声明顺序
 */
public record BusinessScene(String id, String name, List<TriggerBinding> bindings) {

    public BusinessScene {
        bindings = bindings == null ? List.of() : List.copyOf(bindings);
    }

    public BusinessScene(String id, List<TriggerBinding> bindings) {
        this(id, null, bindings);
    }

    public static BusinessScene empty(String id) {
        return new BusinessScene(id, null, List.of());
    }

    public boolean isEmpty() {
        return bindings.isEmpty();
    }

    /** {@code id} 的 UTF-8 字节长度；终端按字节而非字符计数。 */
    public int idByteLength() {
        return id == null ? 0 : id.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    public BusinessScene withBindings(List<TriggerBinding> newBindings) {
        return new BusinessScene(id, name, newBindings);
    }

    public BusinessScene withName(String newName) {
        return new BusinessScene(id, newName, bindings);
    }

    /**
     * {@code business.scenes.replace} 中一个 scene 元素的 wire 形式。
     *
     * <p>刻意不含 {@code name}：终端只按 {@code id} 索引规则组。</p>
     */
    public Map<String, Object> toWire() {
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("id", id);
        wire.put("bindings", bindings.stream().map(TriggerBinding::toWire).toList());
        return wire;
    }

    public Map<String, Object> toPersisted() {
        Map<String, Object> persisted = new LinkedHashMap<>();
        persisted.put("id", id);
        persisted.put("name", name);
        persisted.put("bindings", bindings.stream().map(TriggerBinding::toPersisted).toList());
        return persisted;
    }

    /**
     * 从**部署记录**里固化的形态还原。
     *
     * <p>注意它不是 {@link #toWire()} 的逆：部署记录为了让"设备当时收到的是什么"可以逐字核对与
     * 恢复，在 wire 之上多存了 {@code triggerId} / {@code source} / {@code contextRef}（见
     * 编译期的运行时元数据），因为这些是平台侧的语义，
     * 丢了就再也拼不回绑定与上下文的对应关系。</p>
     */
    @SuppressWarnings("unchecked")
    public static BusinessScene fromPersisted(Map<String, Object> persisted) {
        if (persisted == null) {
            return null;
        }
        Object rawId = persisted.get("id");
        if (!(rawId instanceof String sceneId) || sceneId.isBlank()) {
            return null;
        }
        List<TriggerBinding> restored = new ArrayList<>();
        if (persisted.get("bindings") instanceof List<?> list) {
            for (Object item : list) {
                TriggerBinding binding = item instanceof Map<?, ?> raw
                        ? TriggerBinding.fromPersisted((Map<String, Object>) raw) : null;
                if (binding != null) {
                    restored.add(binding);
                }
            }
        }
        Object name = persisted.get("name");
        return new BusinessScene(sceneId, name instanceof String text ? text : null, restored);
    }
}
