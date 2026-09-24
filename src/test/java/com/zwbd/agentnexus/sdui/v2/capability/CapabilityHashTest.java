package com.zwbd.agentnexus.sdui.v2.capability;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Schema hash：终端定义的算法。
 *
 * <p>算法是**终端定义的**（接入指南 §3.1 / §3.2）：64 位小写 SHA-256，对终端发来的原始字节计算。
 * 平台不再做 JSON 规范化——规范化后的字节与终端实际发送的不是同一串，用它当 hash 会导致每次连接
 * 都判定缓存未命中，而现象是"缓存永远不生效"，不是报错。</p>
 */
class CapabilityHashTest {

    @Test
    @DisplayName("hash 为 64 位小写十六进制，与标准 SHA-256 一致")
    void matchesStandardSha256() {
        String hash = CapabilityHash.sha256Hex("abc");

        // 标准测试向量，用来锁住"没有引入任何平台自定义变换"
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hash);
        assertEquals(CapabilityHash.HASH_LENGTH, hash.length());
    }

    @Test
    @DisplayName("同一字节序列结果稳定，且只由字节决定")
    void stableAndContentAddressed() {
        byte[] raw = "{\"triggers\":[\"button.pwr.short_press\"]}".getBytes(StandardCharsets.UTF_8);

        assertEquals(CapabilityHash.sha256Hex(raw), CapabilityHash.sha256Hex(raw));
        // 键顺序不同的文本是不同字节，就是不同 hash —— 这正是"不做规范化"的含义
        assertFalse(CapabilityHash.sha256Hex("{\"a\":1}").equals(CapabilityHash.sha256Hex("{\"a\": 1}")));
    }

    @Test
    @DisplayName("空值处理为 null，不抛异常")
    void nullSafe() {
        assertNull(CapabilityHash.sha256Hex((byte[]) null));
        assertNull(CapabilityHash.sha256Hex((String) null));
    }

    @Test
    @DisplayName("形状校验只接受 64 位小写十六进制")
    void wellFormedCheck() {
        assertTrue(CapabilityHash.isWellFormed(CapabilityHash.sha256Hex("abc")));
        assertFalse(CapabilityHash.isWellFormed(null));
        assertFalse(CapabilityHash.isWellFormed("abc"));
        assertFalse(CapabilityHash.isWellFormed("A".repeat(64)), "大写不接受");
        assertFalse(CapabilityHash.isWellFormed("g".repeat(64)), "非十六进制字符不接受");
    }
}
