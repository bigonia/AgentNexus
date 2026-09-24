package com.zwbd.agentnexus.sdui.v2.capability;

import java.util.Optional;

/**
 * 终端两份 Schema 的种类。
 *
 * <p>终端接入指南 §3.1 规定平台按 {@code kind + hash} 缓存并分别请求；§3.2 规定
 * Schema 分片帧的首字节类型字段（{@code byte 1}）用 0 表示 command、1 表示 ui。
 * 两份 Schema 独立缓存、独立校验，任意一份未命中就只请求该份。</p>
 */
public enum SchemaKind {

    /** Command Schema：triggers / responses / requests / sections / indexed_surface。 */
    COMMAND("command", 0),

    /** UI Schema：主视图模式、模板、菜单原生按键、索引面限制。 */
    UI("ui", 1);

    private final String wireName;
    private final int binaryKind;

    SchemaKind(String wireName, int binaryKind) {
        this.wireName = wireName;
        this.binaryKind = binaryKind;
    }

    /** {@code device.schema.get} / {@code device.schema.begin} 的 {@code kind} 取值。 */
    public String wireName() {
        return wireName;
    }

    /** Schema 分片帧 {@code byte 1} 的取值。 */
    public int binaryKind() {
        return binaryKind;
    }

    public static Optional<SchemaKind> fromWire(String value) {
        if (value == null) {
            return Optional.empty();
        }
        for (SchemaKind kind : values()) {
            if (kind.wireName.equals(value)) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }

    public static Optional<SchemaKind> fromBinary(int value) {
        for (SchemaKind kind : values()) {
            if (kind.binaryKind == value) {
                return Optional.of(kind);
            }
        }
        return Optional.empty();
    }
}
