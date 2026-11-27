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

    /** 设备 → 它声明过的那份 Schema 的关联（增量 1）：让留存下来的快照有入口装回设备身上。 */
    private final DeviceCapabilityLinkStore links;

    /** 每台设备的协商进度与已绑定的两份 Schema。 */
    private final Map<String, Negotiation> negotiations = new ConcurrentHashMap<>();

    public CapabilityRegistryV2(CapabilitySnapshotStore snapshots, DeviceCapabilityLinkStore links) {
        this.snapshots = snapshots;
        this.links = links;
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
        if (kind == SchemaKind.COMMAND && !validV3Command(cached)) {
            cache.remove(key);
            return false;
        }
        cache.put(key, cached);
        assign(deviceId, negotiation, cached);
        log.debug("Schema 缓存命中: device={}, kind={}, hash={}", deviceId, kind, abbreviate(hash));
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
        if (schema.kind() == SchemaKind.COMMAND && !validV3Command(schema)) {
            markFailed(deviceId, "command schema 不是有效的 lcd085.v3 模型");
            return;
        }
        cache.put(new SchemaKey(schema.kind(), schema.hash()), schema);
        // 留存原始字节：重启后要靠它重算 SHA-256 自证（R25 / 指南 §3.1）
        snapshots.save(schema);
        assign(deviceId, negotiation, schema);
        log.info("设备能力 Schema 已校验并持久化: device={}, kind={}, hash={}, bytes={}",
                deviceId, schema.kind(), abbreviate(schema.hash()), schema.raw().length);
    }

    public Readiness readinessOf(String deviceId) {
        Negotiation negotiation = negotiations.get(deviceId);
        return negotiation == null ? Readiness.HELLO_PENDING : negotiation.readiness;
    }

    private boolean validV3Command(TerminalSchema schema) {
        try {
            return TerminalSchemaProjection.project(schema.json(), null, null) != null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    /** 平台已下发 {@code device.schemas.ready}，等终端确认。 */
    public void markReadySent(String deviceId) {
        Negotiation negotiation = negotiations.get(deviceId);
        if (negotiation != null && negotiation.readiness == Readiness.SCHEMA_PENDING) {
            negotiation.readiness = Readiness.READY_SENT;
        }
    }

    /** 终端主动上报 {@code device.ready}：业务可用边界。 */
    public boolean markReady(String deviceId) {
        Negotiation negotiation = negotiations.get(deviceId);
        if (negotiation == null) {
            return false;
        }
        synchronized (negotiation) {
            if (negotiation.readiness == Readiness.READY) {
                return false;
            }
            if (negotiation.commandSchema == null || negotiation.uiSchema == null) {
                markFailed(deviceId, "device.ready 早于两份 Schema 就位");
                return false;
            }
            negotiation.readiness = Readiness.READY;
            negotiation.failure = null;
        }
        log.info("设备业务可用: device={}", deviceId);
        return true;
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
        return projectSafely(command, ui);
    }

    /**
     * 设备**声明过**的能力：内存协商态优先，取不到时回落到留存的关联 + 快照。
     *
     * <h2>它和 {@link #schemaFor} 的区别，以及为什么不能合并</h2>
     * <p>{@code schemaFor} 回答"**此刻**这台设备的能力"——下发门禁必须用它：设备没协商完就不许下发，
     * 不能拿一份旧快照冒充"现在可用"（{@code sectionTypes} 的注释已写明这一点）。</p>
     * <p>本方法回答的是编辑期的问题："这台设备**支持什么**"。业务模型 §10 要求设备离线时也能配置与预检，
     * 所以这里读的是留存的关联（增量 1）。它**只给编辑期**（编译 / 诊断 / 动作清单）用，
     * 不许拿它去放行下发。</p>
     *
     * <p>回退仍然要自证：留存快照必须能用原始字节重算出声明的 hash，否则宁可当"不知道"，
     * 也不把可疑内容当成能力事实——"不知道"不假装成"没有"，更不假装成"有"。</p>
     */
    public Optional<CapabilitySchemaV2> knownSchemaFor(String deviceId) {
        Optional<CapabilitySchemaV2> live = schemaFor(deviceId);
        if (live.isPresent()) {
            return live;
        }
        if (deviceId == null || deviceId.isBlank()) {
            return Optional.empty();
        }
        Map<SchemaKind, String> stored = links.linksOf(deviceId);
        TerminalSchema command = persistedSchema(deviceId, SchemaKind.COMMAND, stored.get(SchemaKind.COMMAND));
        if (command == null) {
            return Optional.empty();
        }
        TerminalSchema ui = persistedSchema(deviceId, SchemaKind.UI, stored.get(SchemaKind.UI));
        return projectSafely(command.json(), ui == null ? null : ui.json());
    }

    private Optional<CapabilitySchemaV2> projectSafely(JsonNode command, JsonNode ui) {
        try {
            return Optional.ofNullable(TerminalSchemaProjection.project(command, ui, null));
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }

    /** 按留存的 hash 取回快照并自证；取不到或自证失败都返回 {@code null}（调用方据此当真"不知道"）。 */
    private TerminalSchema persistedSchema(String deviceId, SchemaKind kind, String hash) {
        if (hash == null || hash.isBlank()) {
            return null;
        }
        TerminalSchema schema = snapshots.find(kind, hash).orElse(null);
        if (schema == null) {
            log.warn("设备关联的能力快照缺失: device={}, kind={}, hash={}", deviceId, kind, abbreviate(hash));
            return null;
        }
        if (!schema.verifies(hash)) {
            log.warn("设备关联的能力快照自证失败，已忽略: device={}, kind={}, hash={}",
                    deviceId, kind, abbreviate(hash));
            return null;
        }
        return schema;
    }

    /** Persist live schema associations once the device has an owner. */
    public void persistClaimedSchemas(String deviceId) {
        for (SchemaKind kind : SchemaKind.values()) {
            rawSchemaFor(deviceId, kind).ifPresent(schema -> links.link(deviceId, kind, schema.hash()));
        }
    }

    /** 终端上报的原始 Schema（写库、重算 hash、透传给调试台时使用）。 */
    public Optional<TerminalSchema> rawSchemaFor(String deviceId, SchemaKind kind) {
        Negotiation negotiation = negotiations.get(deviceId);
        if (negotiation == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(kind == SchemaKind.COMMAND ? negotiation.commandSchema : negotiation.uiSchema);
    }

    /** Editing-only raw snapshot; persisted content is verified against its linked hash. */
    public Optional<TerminalSchema> knownRawSchemaFor(String deviceId, SchemaKind kind) {
        Optional<TerminalSchema> live = rawSchemaFor(deviceId, kind);
        if (live.isPresent()) return live;
        if (deviceId == null || deviceId.isBlank()) return Optional.empty();
        return Optional.ofNullable(persistedSchema(deviceId, kind, links.linksOf(deviceId).get(kind)));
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

    /**
     * 把一份已校验的 Schema 绑到该设备的协商上下文，并记下"这台设备用的是这一份"。
     *
     * <p>关联必须落库：内存协商态在断连、接管或平台重启后就没了，而"设备离线时也要能配置、
     * 能预检"要求这份对应关系活得更久（业务模型 §10）。</p>
     */
    private void assign(String deviceId, Negotiation negotiation, TerminalSchema schema) {
        if (schema.kind() == SchemaKind.COMMAND) {
            negotiation.commandSchema = schema;
        } else {
            negotiation.uiSchema = schema;
        }
        links.link(deviceId, schema.kind(), schema.hash());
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
