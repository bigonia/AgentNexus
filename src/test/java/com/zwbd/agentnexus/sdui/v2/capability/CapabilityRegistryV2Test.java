package com.zwbd.agentnexus.sdui.v2.capability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.v2.sim.SimulatedLcd085Device;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 能力协商闸门。
 *
 * <p>守住一条边界：**只有 {@code device.ready} 之后业务才可用**。{@code device.schemas.ready}
 * 只是平台发出的、终端还没确认的请求；把它当成就绪会让平台在终端尚未接受配置时开始下发，
 * 现象是"配置下发失败但平台已记为生效"。</p>
 */
class CapabilityRegistryV2Test {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final String COMMAND_JSON = SimulatedLcd085Device.COMMAND_SCHEMA_JSON;
    private static final String UI_JSON = SimulatedLcd085Device.UI_SCHEMA_JSON;

    private final InMemoryCapabilitySnapshotStore snapshotStore = new InMemoryCapabilitySnapshotStore();
    private final InMemoryDeviceCapabilityLinkStore linkStore = new InMemoryDeviceCapabilityLinkStore();
    private final CapabilityRegistryV2 registry = new CapabilityRegistryV2(snapshotStore, linkStore);

    @Test
    @DisplayName("未收到 hello 时无协商上下文，且不允许业务下发")
    void beforeHelloNothingAllowed() {
        assertEquals(CapabilityRegistryV2.Readiness.HELLO_PENDING, registry.readinessOf("dev-1"));
        assertFalse(registry.businessAllowed("dev-1"));
        assertTrue(registry.missingKind("dev-1").isEmpty());
    }

    @Test
    @DisplayName("hello 之后进入待取 Schema，缺失顺序为先 command 后 ui")
    void helloStartsSchemaPending() {
        String commandHash = CapabilityHash.sha256Hex(COMMAND_JSON);

        registry.onHello("dev-1", "lcd085.v2", commandHash, "ui-hash");

        assertEquals(CapabilityRegistryV2.Readiness.SCHEMA_PENDING, registry.readinessOf("dev-1"));
        assertFalse(registry.businessAllowed("dev-1"), "schema 未齐，业务不可用");
        assertEquals(Optional.of(SchemaKind.COMMAND), registry.missingKind("dev-1"));
        assertEquals(Optional.of(commandHash), registry.declaredHashOf("dev-1", SchemaKind.COMMAND));
    }

    @Test
    @DisplayName("两份 Schema 就位后仍不可用，必须等终端 device.ready")
    void readyRequiresTerminalConfirmation() throws Exception {
        negotiateBoth("dev-1");

        assertTrue(registry.allResolved("dev-1"));
        assertEquals(CapabilityRegistryV2.Readiness.SCHEMA_PENDING, registry.readinessOf("dev-1"));

        registry.markReadySent("dev-1");
        assertEquals(CapabilityRegistryV2.Readiness.READY_SENT, registry.readinessOf("dev-1"));
        assertFalse(registry.businessAllowed("dev-1"), "schemas.ready 只是平台发出，终端未确认");

        registry.markReady("dev-1");
        assertEquals(CapabilityRegistryV2.Readiness.READY, registry.readinessOf("dev-1"));
        assertTrue(registry.businessAllowed("dev-1"));
    }

    @Test
    @DisplayName("device.ready 早于 Schema 就位时判定失败，不放行业务")
    void prematureReadyFails() {
        registry.onHello("dev-1", "lcd085.v2", "h1", "h2");

        registry.markReady("dev-1");

        assertEquals(CapabilityRegistryV2.Readiness.FAILED, registry.readinessOf("dev-1"));
        assertFalse(registry.businessAllowed("dev-1"));
        assertTrue(registry.failureOf("dev-1").isPresent());
    }

    @Test
    @DisplayName("Schema 内容 hash 与 hello 声明不一致时失败，且不写入缓存")
    void hashMismatchIsRejected() throws Exception {
        registry.onHello("dev-1", "lcd085.v2", CapabilityHash.sha256Hex("别的字节"), "ui-hash");

        registry.bind("dev-1", schema(SchemaKind.COMMAND, COMMAND_JSON));

        assertEquals(CapabilityRegistryV2.Readiness.FAILED, registry.readinessOf("dev-1"));
        assertEquals(0, registry.cachedSchemaCount(), "可疑内容不得进入缓存");
    }

    @Test
    @DisplayName("hello 声明不做大小写敏感处理，大小写不同的等价 hash 仍可绑定")
    void declaredHashIsNormalized() throws Exception {
        registry.onHello("dev-1", "lcd085.v2", CapabilityHash.sha256Hex(COMMAND_JSON).toUpperCase(), "ui-hash");

        registry.bind("dev-1", schema(SchemaKind.COMMAND, COMMAND_JSON));

        assertEquals(CapabilityRegistryV2.Readiness.SCHEMA_PENDING, registry.readinessOf("dev-1"));
        assertTrue(registry.rawSchemaFor("dev-1", SchemaKind.COMMAND).isPresent());
    }

    @Test
    @DisplayName("缓存只在字节自证通过时被复用")
    void cacheHitRequiresSelfProof() throws Exception {
        String commandHash = CapabilityHash.sha256Hex(COMMAND_JSON);
        String uiHash = CapabilityHash.sha256Hex(UI_JSON);

        // 另一台同固件设备先把两份 Schema 灌进全局缓存
        registry.onHello("dev-a", "lcd085.v2", commandHash, uiHash);
        registry.bind("dev-a", schema(SchemaKind.COMMAND, COMMAND_JSON));
        registry.bind("dev-a", schema(SchemaKind.UI, UI_JSON));

        // dev-b 声明同一个 command hash，应直接从缓存补齐
        registry.onHello("dev-b", "lcd085.v2", commandHash, uiHash);
        assertTrue(registry.bindFromCache("dev-b", SchemaKind.COMMAND));
        assertTrue(registry.rawSchemaFor("dev-b", SchemaKind.COMMAND).isPresent());

        // 声明一个缓存里没有的 hash，不得命中
        registry.onHello("dev-c", "lcd085.v2", CapabilityHash.sha256Hex("unknown"), uiHash);
        assertFalse(registry.bindFromCache("dev-c", SchemaKind.COMMAND));
    }

    @Test
    @DisplayName("能力投影把 platform.trigger.* 归一为 platform.trigger，并按 v2 词汇暴露动作")
    void projectionNormalizesTriggerWildcard() throws Exception {
        negotiateBoth("dev-1");
        registry.markReady("dev-1");

        CapabilitySchemaV2 schema = registry.schemaFor("dev-1").orElseThrow();

        assertEquals("platform", schema.trigger("platform.trigger").source());
        assertTrue(schema.action("business.scenes.replace").usableInRequest());
        assertTrue(schema.action("feedback.rgb.off").usableInBinding());
        assertEquals("128x128", schema.surface().screen().width() + "x"
                + schema.surface().screen().height());
    }

    @Test
    @DisplayName("同一动作同时声明为 response 和 request 时合并用途而不丢失能力")
    void projectionMergesActionUsagesDeclaredInBothLists() throws Exception {
        String command = """
                {"protocol_version":"lcd085.v3","schema_version":3,
                 "commands":[{"name":"shared.action","invocable_from":["request","binding"]}],
                 "triggers":["button.{pwr|plus}.short_press"],
                 "binding":{"steps":"step[1..4]"},"events":["business.interaction"]}
                """;
        registry.onHello("dev-1", "lcd085.v3", CapabilityHash.sha256Hex(command),
                CapabilityHash.sha256Hex(UI_JSON));
        registry.bind("dev-1", schema(SchemaKind.COMMAND, command));
        registry.bind("dev-1", schema(SchemaKind.UI, UI_JSON));

        CapabilitySchemaV2.ActionSpec action = registry.schemaFor("dev-1").orElseThrow()
                .actions().stream().filter(candidate -> candidate.name().equals("shared.action"))
                .findFirst().orElseThrow();

        assertEquals(1, registry.schemaFor("dev-1").orElseThrow().actions().stream()
                .filter(candidate -> candidate.name().equals("shared.action")).count());
        assertTrue(action.usableInBinding());
        assertTrue(action.usableInRequest());
    }

    @Test
    @DisplayName("连接关闭清理协商上下文，全局 Schema 缓存保留")
    void forgetDeviceKeepsGlobalCache() throws Exception {
        negotiateBoth("dev-1");
        int cached = registry.cachedSchemaCount();

        registry.forgetDevice("dev-1");

        assertEquals(CapabilityRegistryV2.Readiness.HELLO_PENDING, registry.readinessOf("dev-1"));
        assertEquals(cached, registry.cachedSchemaCount());
    }

    // ── 增量 1：设备 ↔ 能力 Schema 关联（离线可读） ──

    @Test
    @DisplayName("绑定 Schema 时记下设备关联，离线读取才有依据")
    void bindingRecordsDeviceLink() throws Exception {
        negotiateBoth("dev-1");

        assertEquals(CapabilityHash.sha256Hex(COMMAND_JSON),
                linkStore.linksOf("dev-1").get(SchemaKind.COMMAND));
        assertEquals(CapabilityHash.sha256Hex(UI_JSON),
                linkStore.linksOf("dev-1").get(SchemaKind.UI));
    }

    @Test
    @DisplayName("平台重启后协商态消失，但设备声明过的能力仍读得出来")
    void knownSchemaSurvivesRestart() throws Exception {
        negotiateBoth("dev-1");

        // 模拟重启：同一份留存（快照 + 关联），全新的注册表实例
        CapabilityRegistryV2 restarted = new CapabilityRegistryV2(snapshotStore, linkStore);

        assertTrue(restarted.schemaFor("dev-1").isEmpty(), "重启后没有在线协商态，当前能力为空");
        CapabilitySchemaV2 known = restarted.knownSchemaFor("dev-1").orElseThrow();
        assertTrue(known.action("business.scenes.replace").usableInRequest(),
                "离线读取必须给出设备声明过的动作，而不是空壳");
        assertTrue(known.trigger("platform.trigger").source().equals("platform"));
    }

    @Test
    @DisplayName("留存快照自证失败时按“不知道”处理，不把可疑内容当成能力")
    void knownSchemaRejectsTamperedSnapshot() throws Exception {
        negotiateBoth("dev-1");
        // 用同一个声明 hash 覆盖快照内容：hash 对不上即视为不可信
        byte[] tampered = "{\"tampered\":true}".getBytes(StandardCharsets.UTF_8);
        snapshotStore.save(new TerminalSchema(SchemaKind.COMMAND,
                CapabilityHash.sha256Hex(COMMAND_JSON), tampered, MAPPER.readTree(tampered)));

        CapabilityRegistryV2 restarted = new CapabilityRegistryV2(snapshotStore, linkStore);

        assertTrue(restarted.knownSchemaFor("dev-1").isEmpty());
    }

    // ── 辅助 ──

    private void negotiateBoth(String deviceId) throws Exception {
        registry.onHello(deviceId, "lcd085.v2",
                CapabilityHash.sha256Hex(COMMAND_JSON), CapabilityHash.sha256Hex(UI_JSON));
        registry.bind(deviceId, schema(SchemaKind.COMMAND, COMMAND_JSON));
        registry.bind(deviceId, schema(SchemaKind.UI, UI_JSON));
    }

    private static TerminalSchema schema(SchemaKind kind, String json) throws Exception {
        byte[] raw = json.getBytes(StandardCharsets.UTF_8);
        JsonNode node = MAPPER.readTree(raw);
        return new TerminalSchema(kind, CapabilityHash.sha256Hex(raw), raw, node);
    }
}
