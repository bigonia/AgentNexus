package com.zwbd.agentnexus.sdui.orchestration.model;

/**
 * 值类型契约。业务模型 §3 把触发器交给环节的值限定为这五种；
 * M4 的契约校验与编辑器"一键插入转换"都按它判定（只有 {@code text ↔ audio} 允许插入转换）。
 *
 * <p>它不是"动作的入参 JSON 类型"，而是**值的种类**：`text` 是文本、`audio` 是一段音频资源、
 * `image` 是一张图、`series` 是一串数据点、`number` 是一个数。</p>
 */
public enum ValueType {

    TEXT("text"),
    NUMBER("number"),
    BOOLEAN("boolean"),
    SERIES("series"),
    IMAGE("image"),
    AUDIO("audio"),
    PRODUCT("product");

    private final String id;

    ValueType(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    /**
     * @return 匹配的契约，未知名返回 {@code null}——**不兜底成 TEXT**：
     *         契约名称写错必须能被 M4 报出来，静默兜底会让"类型不符"变成"用起来不对劲"。
     */
    public static ValueType fromId(String id) {
        if (id == null) {
            return null;
        }
        String normalized = id.trim().toLowerCase(java.util.Locale.ROOT);
        for (ValueType type : values()) {
            if (type.id.equals(normalized)) {
                return type;
            }
        }
        return null;
    }

    /**
     * 本期唯一允许"编辑器一键插入转换"的一对（业务模型 §5.5）：
     * `audio → text` 走 {@code ai.stt}，`text → audio` 走 {@code ai.tts}。
     */
    public static boolean convertible(ValueType from, ValueType to) {
        return (from == AUDIO && to == TEXT) || (from == TEXT && to == AUDIO);
    }
}
