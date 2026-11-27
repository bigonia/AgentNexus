package com.zwbd.agentnexus.sdui.orchestration.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 环节模型的可表达性证据：拿《业务模型》§14 的**真实全量配置**（对讲机）走一遍编解码。
 *
 * <p>为什么用真配置而不是手搓的小样例：§14 是文档里唯一一份"能容纳真实业务落地的全量配置"，
 * 它同时覆盖了多环节、跨设备步骤、两种触发器、值引用、产出、屏幕切换与镜像。
 * 模型只要能把这一份**无损往返**，"能表达"这件事就不需要再靠别的说法证明。</p>
 */
class BusinessDefinitionCodecTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 逐字取自 [业务模型](../../../../../../../../docs/sdui/BUSINESS_MODEL.md) §14（去掉注释）。 */
    private static final String WALKIE_TALKIE_JSON = """
            {
              "id": "biz_walkie",
              "name": "对讲机",
              "description": "与配对设备进行语音对讲",
              "devices": { "local": {}, "target": {} },
              "uis": [
                { "key": "local_main", "owner": "local", "template": "text_section",
                  "fields": { "title": "对讲机", "text": "按住 PWR 说话" } },
                { "key": "peer_main", "owner": "target", "template": "status_section",
                  "fields": { "title": "对讲机" } }
              ],
              "flows": [
                { "key": "record.start",
                  "entry": { "kind": "device", "ui": "local_main",
                             "interaction": "button.pwr.short_press" },
                  "steps": [ { "target": "local", "action": "audio.record.start" } ] },
                { "key": "record.done",
                  "entry": { "kind": "device", "ui": "local_main",
                             "interaction": "button.pwr.long_press" },
                  "steps": [
                    { "target": "local", "action": "audio.record.stop",
                      "produces": { "audio": "@capture.audio" } },
                    { "action": "platform.callback" },
                    { "action": "ai.stt",
                      "with": { "audio": "@capture.audio" },
                      "produces": { "text": "@capture.text" } },
                    { "target": "target", "action": "audio.play",
                      "with": { "audio": "@capture.audio" } },
                    { "target": "target", "action": "ui.show", "ui": "peer_main",
                      "bind": { "value": "@capture.text" } },
                    { "target": "target", "action": "feedback.rgb.set",
                      "with": { "r": 0, "g": 96, "b": 255, "brightness": 35 } }
                  ] },
                { "key": "peer.say",
                  "entry": { "kind": "external", "name": "say", "values": { "value": "text" },
                             "valueDescriptions": { "value": "显示给对端的内容" } },
                  "steps": [
                    { "target": "target", "action": "ui.show", "ui": "peer_main",
                      "bind": { "value": "@peer.say.value" } }
                  ] }
              ],
              "mirror": true
            }
            """;

    @Test
    void uiBindingsRoundTripLiteralTextAndReferences() throws Exception {
        Map<String, Object> config = MAPPER.readValue(WALKIE_TALKIE_JSON, Map.class);
        BusinessDefinition definition = BusinessDefinitionCodec.fromMap(config);
        FlowStep show = new FlowStep(DeviceRole.LOCAL, "ui.show", Map.of(), Map.of(), "local_main",
                Map.of("title", ValueArgument.of("新的标题"),
                        "text", ValueArgument.of("新的正文\n第二行"),
                        "value", ValueArgument.of("@capture.text")));
        Flow flow = Flow.of("show", FlowEntry.external("show", Map.of()), List.of(show));
        BusinessDefinition updated = BusinessDefinition.of(definition.id(), definition.name(), "",
                DeviceSlots.LOCAL_ONLY, definition.uis(), List.of(flow), false);
        BusinessDefinition decoded = BusinessDefinitionCodec.fromMap(BusinessDefinitionCodec.toMap(updated));
        assertEquals(show.bind(), decoded.flows().get(0).steps().get(0).bind());
    }

    @Test
    void canonicalConfigSurvivesRoundTripLosslessly() throws Exception {
        Map<String, Object> original = MAPPER.readValue(WALKIE_TALKIE_JSON, Map.class);

        BusinessDefinition definition = BusinessDefinitionCodec.fromMap(original);
        Map<String, Object> reEncoded = BusinessDefinitionCodec.toMap(definition);

        assertEquals(original, reEncoded, "§14 的全量配置必须无损往返");
        assertEquals(definition, BusinessDefinitionCodec.fromMap(reEncoded),
                "编解码必须回到同一个模型对象");
    }

    @Test
    void modelExpressesTheCanonicalConfig() throws Exception {
        BusinessDefinition definition = BusinessDefinitionCodec.fromMap(
                MAPPER.readValue(WALKIE_TALKIE_JSON, Map.class));

        assertEquals("对讲机", definition.name());
        assertTrue(definition.devices().declaresLocal(), "本机是必填锚点");
        assertTrue(definition.devices().declaresTarget());
        assertFalse(definition.devices().isSingleDevice());

        // 没有初始化环节时，页面列表不会隐式指定初始界面。
        assertTrue(definition.initialUi().isEmpty());

        // 环节① 纯终端、环节② 含续接、环节③ 外部调用
        assertEquals(3, definition.flows().size());
        Flow recordDone = definition.flow("record.done").orElseThrow();
        assertEquals(1, recordDone.callbackIndex(), "续接标记在第 2 步（下标 1）");
        assertTrue(recordDone.deviceTargets().containsAll(List.of(DeviceRole.LOCAL, DeviceRole.TARGET)),
                "同一个环节里同时有本机与对端步骤");

        // §14 这一份里三个环节**都有触发器**（都靠按键或外部调用进入）；
        // "首个环节没有 entry、由平台部署时激活"（R21）是模型的另一种合法形态，
        // 由 initialFlowIsTheOneWithoutEntry 单独覆盖
        assertTrue(definition.flows().stream().noneMatch(Flow::isInitialization));
        assertTrue(definition.initializationFlow().isEmpty());

        // 外部触发器：名称 + 交给环节的值
        Flow peerSay = definition.flow("peer.say").orElseThrow();
        assertEquals(TriggerKind.EXTERNAL, peerSay.entry().kind());
        assertEquals("say", peerSay.entry().name());
        assertEquals(Map.of("say", "peer.say"), definition.externalEntryNames());
        assertEquals(Map.of("peer.say.value", ValueType.TEXT),
                peerSay.entry().valueReferences("peer.say"));
    }

    @Test
    void platformStepsCarryNoTargetAndDeviceStepsDo() throws Exception {
        BusinessDefinition definition = BusinessDefinitionCodec.fromMap(
                MAPPER.readValue(WALKIE_TALKIE_JSON, Map.class));
        Flow recordDone = definition.flow("record.done").orElseThrow();

        FlowStep stop = recordDone.steps().get(0);
        assertTrue(stop.isDeviceStep());
        assertEquals(DeviceRole.LOCAL, stop.target());
        assertEquals(Map.of("audio", ValueReference.of("capture.audio")), stop.produces());

        FlowStep callback = recordDone.steps().get(1);
        assertTrue(callback.isCallback());
        assertTrue(callback.isPlatformStep(), "续接标记不选目标");
        assertTrue(callback.with().isEmpty(), "续接标记不带参数，上下文靠作用域保留");

        FlowStep stt = recordDone.steps().get(2);
        assertTrue(stt.isPlatformStep(), "转换由平台自己做，不落在设备上");
        assertEquals(ValueArgument.Reference.of(ValueReference.of("capture.audio")), stt.with().get("audio"));

        FlowStep rgb = recordDone.steps().get(5);
        assertEquals(ValueArgument.Literal.of(255), rgb.with().get("b"),
                "字面量必须与引用区分开");
    }

    @Test
    void uiShowBindsValuesAtTheStepNotInTheResource() throws Exception {
        BusinessDefinition definition = BusinessDefinitionCodec.fromMap(
                MAPPER.readValue(WALKIE_TALKIE_JSON, Map.class));

        // 界面资源里只有静态字段，没有任何引用
        UiResource peerMain = definition.ui("peer_main").orElseThrow();
        assertEquals(Map.of("title", "对讲机"), peerMain.fields());
        assertEquals(DeviceRole.TARGET, peerMain.owner());

        FlowStep show = definition.flow("record.done").orElseThrow().steps().get(4);
        assertTrue(show.isUiShow());
        assertEquals("peer_main", show.ui());
        assertEquals(Map.of("value", ValueArgument.of("@capture.text")), show.bind());
    }

    @Test
    void producedReferencesReportWhereEachValueComesFrom() throws Exception {
        BusinessDefinition definition = BusinessDefinitionCodec.fromMap(
                MAPPER.readValue(WALKIE_TALKIE_JSON, Map.class));
        Flow recordDone = definition.flow("record.done").orElseThrow();

        assertEquals(Map.of("capture.audio", 0, "capture.text", 2), recordDone.producedReferences(),
                "产出位置是 M4 报'这个值在这里还用不了'的依据（R26）");
    }

    @Test
    void initialFlowIsTheOneWithoutEntry() {
        BusinessDefinition definition = new BusinessDefinition("biz", "业务", "说明",
                DeviceSlots.LOCAL_AND_TARGET,
                List.of(new UiResource("main", DeviceRole.LOCAL, "text_section", Map.of())),
                List.of(Flow.of("first", FlowEntry.initialization(), List.of()),
                        Flow.of("second", FlowEntry.device("main", "button.pwr.short_press"), List.of())),
                true);

        assertEquals("first", definition.initializationFlow().orElseThrow().key());
        assertTrue(definition.usesTarget());
        assertTrue(definition.mirrorEffective());
    }

    @Test
    void singleDeviceConfigDisablesMirror() {
        BusinessDefinition definition = new BusinessDefinition("biz", "业务", "",
                DeviceSlots.LOCAL_ONLY,
                List.of(new UiResource("main", DeviceRole.LOCAL, "text_section", Map.of())),
                List.of(Flow.of("first", FlowEntry.initialization(),
                        List.of(FlowStep.deviceStep(DeviceRole.LOCAL, "audio.record.start")))),
                true);

        assertFalse(definition.usesTarget(), "全程只用本机");
        assertFalse(definition.mirrorEffective(), "单设备下镜像自动失效（R23）");
    }

    @Test
    void valueReferenceSeparatesReferencesFromLiterals() {
        assertTrue(ValueReference.looksLikeReference("@capture.audio"));
        assertFalse(ValueReference.looksLikeReference("capture.audio"));
        assertFalse(ValueReference.looksLikeReference("@"));
        assertNull(ValueReference.parse("capture.audio"));
        assertEquals("capture.audio", ValueReference.parse("@capture.audio").name());
        assertEquals("@capture.audio", ValueReference.parse("@capture.audio").wire());

        assertEquals(ValueArgument.Reference.of(ValueReference.of("x")), ValueArgument.of("@x"));
        assertEquals(ValueArgument.Literal.of(42), ValueArgument.of(42));
        assertEquals(ValueArgument.Literal.of(2), ValueArgument.of("@x".length()),
                "数字不是引用");
        assertThrows(IllegalArgumentException.class, () -> ValueReference.of("  "));
    }

    @Test
    void unknownContractNameIsKeptRatherThanSilentlyDropped() throws Exception {
        String json = """
                { "id": "biz", "name": "n", "devices": { "local": {} },
                  "uis": [], "mirror": false,
                  "flows": [ { "key": "f",
                    "entry": { "kind": "external", "name": "say", "values": { "v": "audioo" } },
                    "steps": [] } ] }
                """;
        BusinessDefinition definition = BusinessDefinitionCodec.fromMap(MAPPER.readValue(json, Map.class));

        FlowEntry entry = definition.flows().get(0).entry();
        assertNotNull(entry);
        assertEquals("audioo", entry.values().get("v"),
                "写下的原始类型名必须原样保留——解析推迟到 valueTypes()，往返才无损");
        assertNull(entry.valueTypes().get("v"), "解析结果为 null，让 M4 报出是哪一格写错了");

        // 写错的定义也必须存得下来（保存不拦，部署前的校验才拦）——往返后原始名字仍在
        Map<String, Object> roundTripped = BusinessDefinitionCodec.toMap(
                BusinessDefinitionCodec.fromMap(MAPPER.readValue(
                        MAPPER.writeValueAsString(BusinessDefinitionCodec.toMap(definition)), Map.class)));
        Map<?, ?> entryNode = (Map<?, ?>) ((List<?>) roundTripped.get("flows")).get(0);
        Map<?, ?> entryValues = (Map<?, ?>) ((Map<?, ?>) entryNode.get("entry")).get("values");
        assertEquals("audioo", entryValues.get("v"), "无损往返：写错的类型名原样回来，不 NPE、不丢失");
    }

    @Test
    void missingLocalSlotIsRepresentableSoValidationCanRejectIt() throws Exception {
        String json = """
                { "id": "biz", "name": "n", "devices": { "target": {} },
                  "uis": [], "flows": [], "mirror": false }
                """;
        BusinessDefinition definition = BusinessDefinitionCodec.fromMap(MAPPER.readValue(json, Map.class));

        assertFalse(definition.devices().declaresLocal(),
                "模型如实表达'本机缺失'，由 M4 报错，而不是在解码期替用户补上");
        assertTrue(definition.usesTarget());
    }

    @Test
    void malformedContainerTypesFailInsteadOfBecomingEmptyConfiguration() {
        assertThrows(IllegalArgumentException.class,
                () -> BusinessDefinitionCodec.fromMap(Map.of("devices", "local")));
        assertThrows(IllegalArgumentException.class,
                () -> BusinessDefinitionCodec.fromMap(Map.of("uis", Map.of())));
        assertThrows(IllegalArgumentException.class,
                () -> BusinessDefinitionCodec.fromMap(Map.of("flows", "not-an-array")));
        assertThrows(IllegalArgumentException.class,
                () -> BusinessDefinitionCodec.fromMap(Map.of("id", 42)));
        assertThrows(IllegalArgumentException.class,
                () -> BusinessDefinitionCodec.fromMap(Map.of("mirror", "true")));
    }

    @Test
    void producesRequiresReferencesWhileUiBindingsAcceptLiteralText() {
        Map<String, Object> invalidProduces = Map.of("id", "biz", "flows", List.of(Map.of(
                "key", "f", "steps", List.of(Map.of("action", "audio.record.stop",
                        "produces", Map.of("audio", "capture.audio"))))));
        Map<String, Object> invalidBind = Map.of("id", "biz", "flows", List.of(Map.of(
                "key", "f", "steps", List.of(Map.of("action", "ui.show",
                        "bind", Map.of("value", "capture.text"))))));

        assertThrows(IllegalArgumentException.class,
                () -> BusinessDefinitionCodec.fromMap(invalidProduces));
        assertEquals(ValueArgument.of("capture.text"),
                BusinessDefinitionCodec.fromMap(invalidBind).flows().get(0).steps().get(0).bind().get("value"));
    }

    @Test
    void missingOrUnknownTriggerKindFailsInsteadOfBecomingDeviceTrigger() {
        Map<String, Object> missingKind = Map.of("id", "biz", "flows", List.of(Map.of(
                "key", "f", "entry", Map.of("ui", "main", "interaction", "button.pwr"),
                "steps", List.of())));
        Map<String, Object> unknownKind = Map.of("id", "biz", "flows", List.of(Map.of(
                "key", "f", "entry", Map.of("kind", "platform_source"),
                "steps", List.of())));

        assertThrows(IllegalArgumentException.class,
                () -> BusinessDefinitionCodec.fromMap(missingKind));
        assertThrows(IllegalArgumentException.class,
                () -> BusinessDefinitionCodec.fromMap(unknownKind));
    }

    @Test
    void deviceSlotDeclarationRejectsUnknownSlotsAndUnmodeledSlotData() {
        assertThrows(IllegalArgumentException.class, () -> BusinessDefinitionCodec.fromMap(Map.of(
                "id", "biz", "devices", Map.of("targte", Map.of()))));
        assertThrows(IllegalArgumentException.class, () -> BusinessDefinitionCodec.fromMap(Map.of(
                "id", "biz", "devices", Map.of("local", Map.of("id", "device-1")))));
        assertThrows(IllegalArgumentException.class, () -> BusinessDefinitionCodec.fromMap(Map.of(
                "id", "biz", "devices", Map.of("target", "device-1"))));
    }

    @Test
    void unknownUiOwnerAndStepTargetFailInsteadOfDefaultingToLocal() {
        Map<String, Object> unknownOwner = Map.of("id", "biz", "uis", List.of(Map.of(
                "key", "main", "owner", "locla", "template", "text_section", "fields", Map.of())));
        Map<String, Object> unknownTarget = Map.of("id", "biz", "flows", List.of(Map.of(
                "key", "f", "steps", List.of(Map.of("target", "remtoe", "action", "audio.play")))));

        assertThrows(IllegalArgumentException.class,
                () -> BusinessDefinitionCodec.fromMap(unknownOwner));
        assertThrows(IllegalArgumentException.class,
                () -> BusinessDefinitionCodec.fromMap(unknownTarget));
    }

    @Test
    void valueTypeParsingIsIndependentOfHostLocale() {
        java.util.Locale original = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"));
            assertEquals(ValueType.IMAGE, ValueType.fromId("IMAGE"));
            assertEquals(ValueType.AUDIO, ValueType.fromId("AUDIO"));
        } finally {
            java.util.Locale.setDefault(original);
        }
    }
}
