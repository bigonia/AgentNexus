package com.zwbd.agentnexus.sdui.v2.capability;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 一份已校验通过的终端 Schema。
 *
 * <p>原始字节必须留存：终端接入指南 §3.1 要求"只有缓存字节重新计算的 SHA-256 与 hello 中的 hash
 * 一致时才能复用"，因此 hash 的权威定义是**终端发来的那份字节**，不是平台重新序列化的结果。
 * 解析结果只作为查询用的投影来源。</p>
 *
 * <p>参数 {@code raw} 未做防御性拷贝：它只在本包内由分片组装器构造，并通过
 * {@link #raw()} 传给需要写库或重算 hash 的调用方。</p>
 */
public record TerminalSchema(SchemaKind kind, String hash, byte[] raw, JsonNode json) {

    public boolean isValid() {
        return kind != null && hash != null && !hash.isBlank() && raw != null && raw.length > 0
                && json != null && json.isObject();
    }

    /** 重新计算原始字节的 SHA-256，用于缓存命中前的自证。 */
    public boolean verifies(String expectedHash) {
        return expectedHash != null && expectedHash.equalsIgnoreCase(CapabilityHash.sha256Hex(raw));
    }
}
