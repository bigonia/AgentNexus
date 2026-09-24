package com.zwbd.agentnexus.sdui.v2.capability;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 终端能力 Schema 缓存与协商状态。
 *
 * <p>对应终端接入指南 §3 的两段事实：</p>
 *
 * <ol>
 *   <li><b>缓存</b>：以 {@code kind + hash} 为键保存**原始字节**与解析结果；两份 Schema
 *       独立缓存、独立命中，任意一份未命中就只请求该份。</li>
 *   <li><b>协商状态</b>：{@code device.hello} → 缺哪份就 {@code device.schema.get(kind)}
 *       → 收分片 → 两份齐了发 {@code device.schemas.ready} → 等终端 {@code device.ready}。
 *       **只有 {@code device.ready} 才是业务可用边界**，{@code device.schemas.ready} 的成功结果
 *       不能提前开放业务下发。</li>
 * </ol>
 *
 * <p>能力目录由 {@link TerminalSchemaProjection} 从终端 Schema 投影而来，注册表自身不做任何
 * 能力推断（R2）。</p>
 */
@Slf4j
@Component
public class CapabilityRegistryV2 {

    /** 一次连接的协商进度。 */
    public enum Readiness {

        /** 连接已建立，还没收到 device.hello。 */
        HELLO_PENDING,

        /** 已知道两份 hash，正在补齐缺失的 Schema。 */
        SCHEMA_PENDING,

        /** 已下发 device.schemas.ready，等终端回 device.ready。 */
        READY_SENT,

        /** 终端已确认，业务下发开放。 */
        READY,

        /** Schema 校验或协商失败。 */
        FAILED;

        /** 是否允许业务下发——只有终端明确 ready 之后才算。 */
        public boolean allowsBusiness() {
            return this == READY;
        }
    }

    private record SchemaKey(SchemaKind kind, String hash) {}

    /**
     * 进程内 Schema 缓存：同一固件的多台设备共享同一份，按 kind + hash 寻址。
     *
     * <p>它是 {@link CapabilitySnapshotStore} 前面的一层，**不是**另一份真值来源——
     * 命中不了就回落到存放处（见 {@link #bindFromCache}）。这样"重启后能力快照还在"
     * 与"同固件多设备不重复上传"两件事可以同时成立。</p>
     */
    private final Map<SchemaKey, TerminalSchema> cache = new ConcurrentHashMap<>();

    /** 跨重启的能力快照存放处（R25）。 */
    private final CapabilitySnapshotStore snapshots;

    /** 每台设备的协商进度与已绑定的两份 Schema。 */
    private final Map<String, Negotiation> negotiations = new ConcurrentHashMap<>();

    public CapabilityRegistryV2(CapabilitySnapshotStore snapshots) {
        this.snapshots = snapshots;
    }

    // ── 协商 ────────────────────────────────────────────────────────────────

    /** 收到 {@code device.hello}：记录协议版本与两份声明 hash。 */
    public void onHello(String deviceId, String protocolVersion, String commandHash, String uiHash) {
        Negotiation negotiation = negotiations.computeIfAbsent(deviceId, key -> new Negotiation());
        negotiation.protocolVersion = protocolVersion;
        negotiation.commandHash = normalize(commandHash);
        negotiation.uiHash = normalize(uiHash);
        negotiation.commandSchema = null;
        negotiation.uiSchema = null;
        negotiation.failure = null;
        negotiation.readiness = Readiness.SCHEMA_PENDING;
        log.info("设备握手: device={}, protocolVersion={}, commandHash={}, uiHash={}",
                deviceId, protocolVersion, abbreviate(negotiation.commandHash), abbreviate(negotiation.uiHash));
    }

    /**
     * 尚未取得的一份 Schema。
     *
     * <p>先 command 后 ui：命令面是业务编译的必需输入，先拿到才能尽快进入编译校验。</p>
     */
    public Optional<SchemaKind> missingKind(String deviceId) {
        Negotiation negotiation = negotiations.get(deviceId);
        if (negotiation == null) {
            return Optional.empty();
        }
        if (negotiation.commandSchema == null) {
            return Optional.of(SchemaKind.COMMAND);
        }
        if (negotiation.uiSchema == null) {
            return Optional.of(SchemaKind.UI);
        }
        return Optional.empty();
    }

    /** 两份 Schema 是否都已就位。 */
    public boolean allResolved(String deviceId) {
        return missingKind(deviceId).isEmpty();
    }

    /**
     * 尝试用全局缓存补齐一份 Schema。
     *
     * <p>只有缓存字节重新计算的 SHA-256 与 hello 声明的 hash 一致时才能复用（§3.1）。</p>
     *
     * @return 是否命中并绑定
     */
    public boolean bindFromCache(String deviceId, SchemaKind kind) {
        Negotiation negotiation = negotiations.get(deviceId);
        if (negotiation == null) {
            return false;
        }
        String hash = declaredHashOf(negotiation, kind);
        if (hash == null) {
            return false;
        }
        SchemaKey key = new SchemaKey(kind, hash);
        TerminalSchema cached = cache.get(key);
        if (cached == null) {
            // 进程内没有：回落到留存的能力快照。这是"平台重启后设备不必重新上传 Schema"的唯一依据（R25）。
            cached = snapshots.find(kind, hash).orElse(null);
            if (cached == null) {
                return false;
            }
            log.info("Schema 快照留存命中，无需终端重传: device={}, kind={}, hash={}",
                    deviceId, kind, abbreviate(hash));
        }
        if (!cached.verifies(hash)) {
            // 缓存字节自证失败：丢弃并重新请求，不能把可疑内容当作能力事实。
            // 留存的快照比进程内缓存更值得怀疑（可能来自更早的固件或被人为改过），
            // 自证是它唯一的防线——hash 的权威定义始终是"终端发来的那份字节"。
            cache.remove(key);
            log.warn("Schema 缓存自证失败，已丢弃: device={}, kind={}, hash={}", deviceId, kind, hash);
            return false;
        }
        cache.put(key, cached);
        assign(negotiation, cached);
        log.info("Schema 缓存命中: device={}, kind={}, hash={}", deviceId, kind, abbreviate(hash));
        return true;
    }

    /**
     * 绑定一份刚从分片流校验通过的 Schema。
     *
     * <p>声明 hash 与内容 hash 不一致时置为失败，且不写入缓存（§3.2）。</p>
     */
    public void bind(String deviceId, TerminalSchema schema) {
        Negotiation negotiation = negotiations.get(deviceId);
        if (negotiation == null) {
            log.warn("收到无协商上下文的 Schema: device={}, kind={}", deviceId, schema.kind());
            return;
        }
        String declared = declaredHashOf(negotiation, schema.kind());
        if (declared != null && !declared.equalsIgnoreCase(schema.hash())) {
            markFailed(deviceId, schema.kind() + " schema 与 hello 声明 hash 不一致");
            return;
        }
        cache.put(new SchemaKey(schema.kind(), schema.hash()), schema);
        // 留存原始字节：重启后要靠它重算 SHA-256 自证（R25 / 指南 §3.1）
        snapshots.save(schema);
        assign(negotiation, schema);
    }

    public Readiness readinessOf(String deviceId) {
        Negotiation negotiation = negotiations.get(deviceId);
        return negotiation == null ? Readiness.HELLO_PENDING : negotiation.readiness;
    }

    /** 平台已下发 {@code device.schemas.ready}，等终端确认。 */
    public void markReadySent(String deviceId) {
        Negotiation negotiation = negotiations.get(deviceId);
        if (negotiation != null && negotiation.readiness == Readiness.SCHEMA_PENDING) {
            negotiation.readiness = Readiness.READY_SENT;
        }
    }

    /** 终端主动上报 {@code device.ready}：业务可用边界。 */
    public void markReady(String deviceId) {
        Negotiation negotiation = negotiations.get(deviceId);
        if (negotiation == null) {
            return;
        }
        if (negotiation.commandSchema == null || negotiation.uiSchema == null) {
            markFailed(deviceId, "device.ready 早于两份 Schema 就位");
            return;
        }
        negotiation.readiness = Readiness.READY;
        negotiation.failure = null;
        log.info("设备业务可用: device={}", deviceId);
    }

    public void markFailed(String deviceId, String reason) {
        Negotiation negotiation = negotiations.computeIfAbsent(deviceId, key -> new Negotiation());
        negotiation.readiness = Readiness.FAILED;
        negotiation.failure = reason;
        log.warn("能力协商失败: device={}, reason={}", deviceId, reason);
    }

    // ── 查询 ────────────────────────────────────────────────────────────────

    /** 设备当前的能力投影；未完成协商时为空。 */
    public Optional<CapabilitySchemaV2> schemaFor(String deviceId) {
        Negotiation negotiation = negotiations.get(deviceId);
        if (negotiation == null || negotiation.commandSchema == null) {
            return Optional.empty();
        }
        JsonNode command = negotiation.commandSchema.json();
        JsonNode ui = negotiation.uiSchema == null ? null : negotiation.uiSchema.json();
        return Optional.ofNullable(TerminalSchemaProjection.project(command, ui, null));
    }

    /** 终端上报的原始 Schema（写库、重算 hash、透传给调试台时使用）。 */
    public Optional<TerminalSchema> rawSchemaFor(String deviceId, SchemaKind kind) {
        Negotiation negotiation = negotiations.get(deviceId);
        if (negotiation == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(kind == SchemaKind.COMMAND ? negotiation.commandSchema : negotiation.uiSchema);
    }

    /** 设备在 hello 中声明的某一份 hash。 */
    public Optional<String> declaredHashOf(String deviceId, SchemaKind kind) {
        Negotiation negotiation = negotiations.get(deviceId);
        if (negotiation == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(declaredHashOf(negotiation, kind));
    }

    /** 设备在 hello 中声明的协议版本。 */
    public Optional<String> protocolVersionOf(String deviceId) {
        return Optional.ofNullable(negotiations.get(deviceId)).map(n -> n.protocolVersion);
    }

    /** 协商失败原因；成功或未失败时为空。 */
    public Optional<String> failureOf(String deviceId) {
        return Optional.ofNullable(negotiations.get(deviceId))
                .map(n -> n.readiness == Readiness.FAILED ? n.failure : null);
    }

    /**
     * 该 kind + hash 是否已有可信缓存。
     *
     * <p>进程内没有时会查留存的能力快照——**这一步决定了平台重启后要不要让设备重新上传两份 Schema**。
     * 只看内存的话，重启必然退化成"每台设备重传一次"，而设备离线时这件事根本做不到。</p>
     */
    public boolean isKnown(SchemaKind kind, String hash) {
        if (hash == null) {
            return false;
        }
        SchemaKey key = new SchemaKey(kind, normalize(hash));
        TerminalSchema cached = cache.get(key);
        if (cached == null) {
            cached = snapshots.find(kind, key.hash()).orElse(null);
        }
        return cached != null && cached.verifies(cached.hash());
    }

    /**
     * 设备是否允许接受业务下发。
     *
     * <p>能力同步完成前平台不得下发业务配置（§3），未通过时抛出协议错误。</p>
     */
    public boolean businessAllowed(String deviceId) {
        return readinessOf(deviceId).allowsBusiness();
    }

    public void requireBusinessAllowed(String deviceId) {
        if (!businessAllowed(deviceId)) {
            throw new ProtocolException(ProtocolErrors.NOT_READY,
                    "设备尚未 device.ready: " + deviceId + ", readiness=" + readinessOf(deviceId));
        }
    }

    public int cachedSchemaCount() {
        return cache.size();
    }

    /** 连接关闭或接管时清理该设备的协商上下文（全局 Schema 缓存保留）。 */
    public void forgetDevice(String deviceId) {
        negotiations.remove(deviceId);
    }

    // ── 内部 ────────────────────────────────────────────────────────────────

    private static void assign(Negotiation negotiation, TerminalSchema schema) {
        if (schema.kind() == SchemaKind.COMMAND) {
            negotiation.commandSchema = schema;
        } else {
            negotiation.uiSchema = schema;
        }
    }

    private static String declaredHashOf(Negotiation negotiation, SchemaKind kind) {
        return kind == SchemaKind.COMMAND ? negotiation.commandHash : negotiation.uiHash;
    }

    private static String normalize(String hash) {
        return hash == null || hash.isBlank() ? null : hash.trim().toLowerCase();
    }

    private static String abbreviate(String hash) {
        return hash == null ? null : hash.substring(0, Math.min(16, hash.length()));
    }

    /** 单台设备的协商上下文。字段只在该设备的消息线程上写，用 {@code volatile} 保证可见性。 */
    private static final class Negotiation {

        private volatile String protocolVersion;
        private volatile String commandHash;
        private volatile String uiHash;
        private volatile TerminalSchema commandSchema;
        private volatile TerminalSchema uiSchema;
        private volatile Readiness readiness = Readiness.HELLO_PENDING;
        private volatile String failure;
    }
}
