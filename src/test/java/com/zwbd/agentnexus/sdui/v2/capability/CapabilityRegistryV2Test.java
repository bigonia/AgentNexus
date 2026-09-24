package com.zwbd.agentnexus.sdui.v2.capability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

    private static final String COMMAND_JSON = """
            {"protocol_version":"lcd085.v2","schema_version":2,
             "triggers":["button.pwr.short_press","platform.trigger.*"],
             "responses":["feedback.rgb.off","platform.interaction.report"],
             "requests":["business.scenes.replace","display.section.set"],
             "sections":["text_section"],
             "indexed_surface":{"sizes":[16,32,64,128],"palette_sizes":[2,4,16],
                                "bits_per_index":[1,2,4],"max_frame_bytes":8192}}
            """;

    private static final String UI_JSON = """
            {"templates":["text_section","metrics_section"],
             "primary_view":{"modes":["template","image","canvas"]},
             "indexed_surface":{"sizes":[16,32,64,128]}}
            """;

    private final CapabilityRegistryV2 registry = new CapabilityRegistryV2(new InMemoryCapabilitySnapshotStore());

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
    @DisplayName("连接关闭清理协商上下文，全局 Schema 缓存保留")
    void forgetDeviceKeepsGlobalCache() throws Exception {
        negotiateBoth("dev-1");
        int cached = registry.cachedSchemaCount();

        registry.forgetDevice("dev-1");

        assertEquals(CapabilityRegistryV2.Readiness.HELLO_PENDING, registry.readinessOf("dev-1"));
        assertEquals(cached, registry.cachedSchemaCount());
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
