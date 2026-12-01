package com.zwbd.agentnexus.sdui.v2.capability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 终端 Schema 分片流的组装与校验。
 *
 * <p>Schema 按窗口拉取：平台每次用 {@code device.schema.get{kind, from, count}} 只要一段，
 * 终端只回这一段。第一窗（{@code from=0}）先发 {@code device.schema.begin} 声明总长与总片数，
 * 之后每窗只发 {@code 0x31} 二进制分片并以请求结果收尾。平台必须校验：</p>
 *
 * <ul>
 *   <li>begin 声明的 kind/hash 与 hello 声明一致（绑定阶段比对）；</li>
 *   <li>分片序号连续（从 0 递增，不允许跳号或重复）；</li>
 *   <li>实收分片数与声明 {@code chunks} 一致；</li>
 *   <li>实收字节数与声明 {@code length} 一致；</li>
 *   <li>原始字节 SHA-256 等于声明 hash；</li>
 *   <li>内容能解析为 JSON object。</li>
 * </ul>
 *
 * <p>任何一项失败都不得确认 ready，也不得缓存失败内容。窗口边界由
 * {@link com.zwbd.agentnexus.sdui.v2.transport.V2SessionBootstrapService} 推进，
 * 这里只负责累计与最终校验。</p>
 */
@Slf4j
@Component
public class SchemaStreamAssembler {

    /** 分片负载上限：字节 1(类型) + 2(序号) + 最多 768 字节 JSON。 */
    public static final int MAX_CHUNK_BYTES = 4 + 768;
    /** Command/UI 是小型能力元数据，不是文件传输；为每份 Schema 固定 64 KiB 上限。 */
    public static final int MAX_SCHEMA_BYTES = 64 * 1024;
    public static final int MAX_CHUNKS = (MAX_SCHEMA_BYTES + 767) / 768;

    private final Map<String, Map<SchemaKind, Stream>> streams = new ConcurrentHashMap<>();
    private final ObjectMapper objectMapper;

    public SchemaStreamAssembler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * {@code device.schema.begin}：登记（或重启）一条待接收的 Schema 流。
     *
     * <p>同一 kind 再次 begin 视为从头重来：第一窗失败重试时终端会重新声明。</p>
     */
    public void begin(String deviceId, SchemaKind kind, String hash, int length, int chunks) {
        if (!CapabilityHash.isWellFormed(hash) || length < 2 || length > MAX_SCHEMA_BYTES) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                    "非法 schema.begin 声明: kind=" + kind + ", length=" + length + ", chunks=" + chunks);
        }
        int minimumChunks = (length + 767) / 768;
        if (chunks < minimumChunks || chunks > Math.min(length, MAX_CHUNKS)) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                    "非法 schema.begin 声明: kind=" + kind + ", length=" + length + ", chunks=" + chunks);
        }
        streams.computeIfAbsent(deviceId, key -> new EnumMap<>(SchemaKind.class))
                .put(kind, new Stream(hash, length, chunks));
        log.debug("开始接收 Schema 分片: device={}, kind={}, length={}, chunks={}", deviceId, kind, length, chunks);
    }

    /**
     * 处理一帧 {@code 0x31} 分片。
     *
     * <pre>
     * payload[0]    Schema 类型：0=command，1=ui
     * payload[1..2] 分片序号，大端 uint16，从 0 连续递增
     * payload[3..]  原始 Schema UTF-8 JSON 字节
     * </pre>
     *
     * @return 是否消费（没有对应活动流时返回 false）
     */
    public boolean append(String deviceId, byte[] payload) {
        if (payload == null || payload.length < 3) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE, "schema 分片过短");
        }
        SchemaKind kind = SchemaKind.fromBinary(payload[0] & 0xFF)
                .orElseThrow(() -> new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                        "未知 schema 分片类型: " + (payload[0] & 0xFF)));
        Map<SchemaKind, Stream> byKind = streams.get(deviceId);
        Stream stream = byKind == null ? null : byKind.get(kind);
        if (stream == null) {
            // 没有 begin 就来的分片：不建立隐式流，丢弃并记录
            return false;
        }
        if (payload.length == 3) {
            discard(deviceId, kind, stream);
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                    "schema 分片必须包含至少一个 JSON 字节");
        }
        int index = ((payload[1] & 0xFF) << 8) | (payload[2] & 0xFF);
        if (index != stream.next) {
            discard(deviceId, kind, stream);
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                    "schema 分片序号不连续: 期望 " + stream.next + "，实际 " + index);
        }
        if (payload.length - 3 > 768) {
            discard(deviceId, kind, stream);
            throw new ProtocolException(ProtocolErrors.FRAME_TOO_LARGE, "schema 分片超过 768 字节");
        }
        if (stream.data.size() + payload.length - 3 > stream.length) {
            discard(deviceId, kind, stream);
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                    "schema 实收字节数超过 begin 声明长度");
        }
        stream.data.write(payload, 3, payload.length - 3);
        stream.next++;
        return true;
    }

    private void discard(String deviceId, SchemaKind kind, Stream stream) {
        Map<SchemaKind, Stream> byKind = streams.get(deviceId);
        if (byKind != null && byKind.remove(kind, stream) && byKind.isEmpty()) {
            streams.remove(deviceId, byKind);
        }
    }

    /** 某份 Schema 的接收进度：已收分片数与 begin 声明的总片数。 */
    public record Progress(int received, int total) {}

    /** 当前窗口进度；没有活动流时返回空。 */
    public Optional<Progress> progress(String deviceId, SchemaKind kind) {
        Map<SchemaKind, Stream> byKind = streams.get(deviceId);
        Stream stream = byKind == null ? null : byKind.get(kind);
        return stream == null ? Optional.empty() : Optional.of(new Progress(stream.next, stream.chunks));
    }

    /**
     * 收尾并校验：所有窗口都收齐后调用，通过则返回可绑定的 Schema。
     *
     * <p>不再有独立的 {@code device.schema.end} 事件——分片数与总长由 begin 声明，
     * 窗口推进由调用方按 {@link #progress} 判断。</p>
     */
    public TerminalSchema finish(String deviceId, SchemaKind kind) {
        Map<SchemaKind, Stream> byKind = streams.get(deviceId);
        Stream stream = byKind == null ? null : byKind.remove(kind);
        if (stream == null) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE, "没有对应的 schema 流: " + kind);
        }
        if (byKind.isEmpty()) {
            streams.remove(deviceId);
        }
        byte[] raw = stream.data.toByteArray();
        if (stream.next != stream.chunks) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                    "schema 分片数不符: 声明 " + stream.chunks + "，实收 " + stream.next);
        }
        if (raw.length != stream.length) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE,
                    "schema 长度不符: 声明 " + stream.length + "，实收 " + raw.length);
        }
        if (!CapabilityHash.sha256Hex(raw).equalsIgnoreCase(stream.hash)) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE, "schema 摘要不匹配");
        }
        JsonNode json;
        try {
            json = objectMapper.readTree(new String(raw, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE, "schema 不是合法 JSON: " + e.getMessage());
        }
        if (json == null || !json.isObject()) {
            throw new ProtocolException(ProtocolErrors.INVALID_ENVELOPE, "schema 必须是 JSON object");
        }
        log.info("Schema 分片校验通过: device={}, kind={}, hash={}, bytes={}", deviceId, kind, stream.hash, raw.length);
        return new TerminalSchema(kind, stream.hash.toLowerCase(), raw, json);
    }

    /** 连接断开或接管时清理未完成的流。 */
    public void clear(String deviceId) {
        streams.remove(deviceId);
    }

    /** 当前是否有等待中的流（用于测试与可观测）。 */
    public Optional<SchemaKind> pendingKind(String deviceId) {
        Map<SchemaKind, Stream> byKind = streams.get(deviceId);
        if (byKind == null || byKind.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(byKind.keySet().iterator().next());
    }

    private static final class Stream {

        private final String hash;
        private final int length;
        private final int chunks;
        private final ByteArrayOutputStream data = new ByteArrayOutputStream();
        private int next;

        private Stream(String hash, int length, int chunks) {
            this.hash = hash;
            this.length = length;
            this.chunks = chunks;
        }
    }
}
