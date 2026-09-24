package com.zwbd.agentnexus.sdui.v2.capability;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Schema hash 计算。
 *
 * <p>算法不再由平台定义，而是**终端定义的**：终端接入指南 §3.1 要求
 * {@code command_schema_hash} / {@code ui_schema_hash} 为 64 位小写 SHA-256，
 * §3.2 要求平台"原始字节 SHA-256 正确"才算分片校验通过。因此：</p>
 *
 * <pre>
 * hash = lowercase(hex(SHA-256(终端发来的 Schema 原始 UTF-8 字节)))
 * </pre>
 *
 * <p>平台不再做 JSON 规范化（旧实现按对象键排序 + 剔除 null 再哈希），因为规范化后的字节
 * 与终端实际发送的字节不是同一串；用规范化值当 hash 会导致每次连接都判定缓存未命中。</p>
 */
public final class CapabilityHash {

    /** hash 的十六进制字符数（SHA-256 全量，不再截断）。 */
    public static final int HASH_LENGTH = 64;

    private CapabilityHash() {}

    /** 原始字节的 SHA-256 十六进制小写。 */
    public static String sha256Hex(byte[] raw) {
        if (raw == null) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return toHex(digest.digest(raw));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** 文本按 UTF-8 编码后的 SHA-256 十六进制小写。 */
    public static String sha256Hex(String text) {
        return text == null ? null : sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    /** 是否是一个形状正确的 hash（64 位十六进制）。 */
    public static boolean isWellFormed(String hash) {
        if (hash == null || hash.length() != HASH_LENGTH) {
            return false;
        }
        for (int i = 0; i < hash.length(); i++) {
            char c = hash.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder hex = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            hex.append(Character.forDigit((b >> 4) & 0xF, 16));
            hex.append(Character.forDigit(b & 0xF, 16));
        }
        return hex.toString();
    }
}
