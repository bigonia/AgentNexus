package com.zwbd.agentnexus.sdui.v2.business;

import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.sim.SimulatedLcd085Device;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 业务配置校验器：规则组结构、终端上限、能力约束。
 *
 * <p>这些用例的实际作用是**把平台放行条件钉在终端声明上**。校验器一旦比终端宽松，现象就是
 * "部署接口返回成功、设备静默不生效"；比终端严格则会让合法配置发不出去。两侧的每一条限制都应对应
 * 一条终端声明的规则。</p>
 */
class BusinessConfigValidatorTest {

    private final V2ProtocolProperties properties = new V2ProtocolProperties();
    private final BusinessConfigValidator validator = new BusinessConfigValidator(properties);

    private static ResponseStep report(String token) {
        return ResponseStep.of(V2Names.ACTION_PLATFORM_REPORT, Map.of("token", token));
    }

    private static TriggerBinding physical(String triggerId, ResponseStep... steps) {
        return new TriggerBinding(triggerId, TriggerSource.PHYSICAL, null, List.of(steps));
    }

    private static TriggerBinding platform(String token, ResponseStep... steps) {
        return new TriggerBinding("platform.trigger", TriggerSource.PLATFORM, token, List.of(steps));
    }

    private static BusinessConfig config(BusinessScene... scenes) {
        return new BusinessConfig("dev-1", 1, List.of(scenes));
    }

    // ── 合法形态 ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("多规则组、同一按键在不同组下做不同事，是合法配置")
    void acceptsSameTriggerInDifferentScenes() {
        BusinessConfig config = config(
                new BusinessScene("dashboard", List.of(
                        physical("button.pwr.short_press",
                                ResponseStep.of("feedback.rgb.set", Map.of("r", 0, "g", 96, "b", 255)),
                                report("rt_dashboard")))),
                new BusinessScene("assistant", List.of(
                        physical("button.pwr.short_press",
                                ResponseStep.of("audio.capture.toggle"),
                                report("rt_assistant")))));

        BusinessConfigValidator.ValidationResult result =
                validator.validate(SimulatedLcd085Device.SCHEMA, config);

        assertTrue(result.ok(), result.errorSummary());
    }

    @Test
    @DisplayName("空规则组列表是合法配置（等价于清空全部规则）")
    void acceptsEmptySceneList() {
        assertTrue(validator.validate(SimulatedLcd085Device.SCHEMA,
                BusinessConfig.empty("dev-1", 1)).ok());
    }

    // ── 规则组结构 ──────────────────────────────────────────────────────────

    @Test
    @DisplayName("规则组数量超过终端上限 8 被拒绝")
    void rejectsTooManyScenes() {
        List<BusinessScene> scenes = new ArrayList<>();
        for (int i = 0; i <= properties.getMaxScenes(); i++) {
            scenes.add(new BusinessScene("s-" + i, List.of(
                    physical("button.pwr.short_press", ResponseStep.of("audio.capture.start")))));
        }

        BusinessConfigValidator.ValidationResult result = validator.validate(
                SimulatedLcd085Device.SCHEMA, new BusinessConfig("dev-1", 1, scenes));

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains("规则组数量"), result.errorSummary());
    }

    @Test
    @DisplayName("scene.id 重复被拒绝")
    void rejectsDuplicateSceneIds() {
        BusinessConfig config = config(
                new BusinessScene("same", List.of(
                        physical("button.pwr.short_press", ResponseStep.of("audio.capture.start")))),
                new BusinessScene("same", List.of(
                        physical("button.plus.short_press", ResponseStep.of("audio.capture.stop")))));

        BusinessConfigValidator.ValidationResult result = validator.validate(SimulatedLcd085Device.SCHEMA, config);

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains("重复"), result.errorSummary());
    }

    @Test
    @DisplayName("scene.id 按 UTF-8 字节计长：中文字符数合规但字节超标也要拒绝")
    void rejectsSceneIdByByteLength() {
        // 11 个汉字 = 33 bytes，字符数看着远低于 31
        BusinessConfig config = config(new BusinessScene("场景标识符超过限制了呢",
                List.of(physical("button.pwr.short_press", ResponseStep.of("audio.capture.start")))));

        BusinessConfigValidator.ValidationResult result = validator.validate(SimulatedLcd085Device.SCHEMA, config);

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains("字节数"), result.errorSummary());
    }

    @Test
    @DisplayName("scene.id 恰好 31 字节时接受，不做字符数判断")
    void acceptsSceneIdAtExactByteLimit() {
        String id = "a".repeat(properties.getMaxSceneIdBytes());
        BusinessConfig config = config(new BusinessScene(id,
                List.of(physical("button.pwr.short_press", ResponseStep.of("audio.capture.start")))));

        assertTrue(validator.validate(SimulatedLcd085Device.SCHEMA, config).ok());
    }

    @Test
    @DisplayName("同一规则组内 trigger 重复被拒绝")
    void rejectsDuplicateTriggerWithinScene() {
        BusinessConfig config = config(new BusinessScene("s-1", List.of(
                physical("button.pwr.short_press", ResponseStep.of("audio.capture.start")),
                physical("button.pwr.short_press", ResponseStep.of("audio.capture.stop")))));

        BusinessConfigValidator.ValidationResult result = validator.validate(SimulatedLcd085Device.SCHEMA, config);

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains(".trigger 在本规则组内重复"), result.errorSummary());
    }

    @Test
    @DisplayName("单个规则组绑定数量超过 16 被拒绝")
    void rejectsTooManyBindingsInScene() {
        List<TriggerBinding> bindings = new ArrayList<>();
        for (int i = 0; i <= properties.getMaxBindingsPerScene(); i++) {
            // 同一 scene 内 trigger 不能重复，用 platform.trigger 的 token 区分
            bindings.add(platform("pt_" + i, ResponseStep.of("audio.capture.start")));
        }

        BusinessConfigValidator.ValidationResult result = validator.validate(SimulatedLcd085Device.SCHEMA,
                config(new BusinessScene("s-1", bindings)));

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains("bindings 数量"), result.errorSummary());
    }

    // ── 绑定与 token ────────────────────────────────────────────────────────

    @Test
    @DisplayName("云端 Trigger 缺少 token 被拒绝")
    void rejectsPlatformTriggerWithoutToken() {
        BusinessConfig config = config(new BusinessScene("s-1", List.of(
                platform(null, ResponseStep.of("audio.capture.start")))));

        BusinessConfigValidator.ValidationResult result = validator.validate(SimulatedLcd085Device.SCHEMA, config);

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains("必须携带 token"), result.errorSummary());
    }

    @Test
    @DisplayName("物理 Trigger 携带 token 被拒绝")
    void rejectsPhysicalTriggerWithToken() {
        BusinessConfig config = config(new BusinessScene("s-1", List.of(
                new TriggerBinding("button.pwr.short_press", TriggerSource.PHYSICAL, "pt_whatever",
                        List.of(ResponseStep.of("audio.capture.start"))))));

        assertFalse(validator.validate(SimulatedLcd085Device.SCHEMA, config).ok());
    }

    @Test
    @DisplayName("云端 token 在本配置内重复被拒绝（跨规则组也不允许）")
    void rejectsDuplicateTokenAcrossScenes() {
        BusinessConfig config = config(
                new BusinessScene("s-1", List.of(platform("pt_same", ResponseStep.of("audio.capture.start")))),
                new BusinessScene("s-2", List.of(platform("pt_same", ResponseStep.of("audio.capture.stop")))));

        BusinessConfigValidator.ValidationResult result = validator.validate(SimulatedLcd085Device.SCHEMA, config);

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains("token 在本配置内重复"), result.errorSummary());
    }

    @Test
    @DisplayName("上报 token 超过终端上限 95 bytes 被拒绝")
    void rejectsOversizedReportToken() {
        BusinessConfig config = config(new BusinessScene("s-1", List.of(
                physical("button.pwr.short_press", ResponseStep.of("audio.capture.start"),
                        report("rt_" + "x".repeat(TriggerBinding.REPORT_TOKEN_MAX_BYTES))))));

        BusinessConfigValidator.ValidationResult result = validator.validate(SimulatedLcd085Device.SCHEMA, config);

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains("超过终端上限"), result.errorSummary());
    }

    // ── 响应序列 ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("响应序列为空被拒绝（终端要求 1～4 个动作）")
    void rejectsEmptyResponseList() {
        BusinessConfig config = config(new BusinessScene("s-1", List.of(
                new TriggerBinding("button.pwr.short_press", TriggerSource.PHYSICAL, null, List.of()))));

        BusinessConfigValidator.ValidationResult result = validator.validate(SimulatedLcd085Device.SCHEMA, config);

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains("不能为空"), result.errorSummary());
    }

    @Test
    @DisplayName("响应序列超过 4 个动作被拒绝")
    void rejectsTooManyResponses() {
        BusinessConfig config = config(new BusinessScene("s-1", List.of(
                physical("button.pwr.short_press",
                        ResponseStep.of("audio.capture.start"),
                        ResponseStep.of("audio.capture.stop"),
                        ResponseStep.of("feedback.rgb.off"),
                        ResponseStep.of("feedback.rgb.set", Map.of("r", 1, "g", 2, "b", 3)),
                        report("rt_x")))));

        BusinessConfigValidator.ValidationResult result = validator.validate(SimulatedLcd085Device.SCHEMA, config);

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains("超过上限"), result.errorSummary());
    }

    @Test
    @DisplayName("未在能力 Schema 中声明的动作被拒绝")
    void rejectsUnknownAction() {
        BusinessConfig config = config(new BusinessScene("s-1", List.of(
                physical("button.pwr.short_press", ResponseStep.of("display.section.show")))));

        assertFalse(validator.validate(SimulatedLcd085Device.SCHEMA, config).ok());
    }

    @Test
    @DisplayName("只声明平台请求的动作不能出现在本地响应序列中")
    void rejectsRequestOnlyAction() {
        BusinessConfig config = config(new BusinessScene("s-1", List.of(
                physical("button.pwr.short_press", ResponseStep.of("system.reboot")))));

        BusinessConfigValidator.ValidationResult result = validator.validate(SimulatedLcd085Device.SCHEMA, config);

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains("不允许用于本地绑定"), result.errorSummary());
    }

    @Test
    @DisplayName("未在能力 Schema 中声明的 Trigger 被拒绝")
    void rejectsUnknownTrigger() {
        BusinessConfig config = config(new BusinessScene("s-1", List.of(
                physical("button.middle.short_press", ResponseStep.of("audio.capture.start")))));

        BusinessConfigValidator.ValidationResult result = validator.validate(SimulatedLcd085Device.SCHEMA, config);

        assertFalse(result.ok());
        assertTrue(result.errorSummary().contains("不在设备能力 Schema 中"), result.errorSummary());
    }

    @Test
    @DisplayName("参数越界与缺失必填参数被拒绝")
    void rejectsBadParams() {
        BusinessConfig outOfRange = config(new BusinessScene("s-1", List.of(
                physical("button.pwr.short_press",
                        ResponseStep.of("feedback.rgb.set", Map.of("r", 300, "g", 0, "b", 0))))));
        assertTrue(validator.validate(SimulatedLcd085Device.SCHEMA, outOfRange)
                .errorSummary().contains("大于上限"));

        BusinessConfig missingRequired = config(new BusinessScene("s-1", List.of(
                physical("button.pwr.short_press",
                        ResponseStep.of("feedback.rgb.set", Map.of("r", 1))))));
        assertTrue(validator.validate(SimulatedLcd085Device.SCHEMA, missingRequired)
                .errorSummary().contains("缺少必填参数"));
    }

    // ── 与视图的冲突预检 ────────────────────────────────────────────────────

    @Test
    @DisplayName("菜单视图 + 绑定原生按键的规则组被判为 ui_rule_conflict")
    void detectsMenuNativeKeyConflict() {
        BusinessScene scene = new BusinessScene("menu-scene", List.of(
                physical("button.plus.short_press", report("rt_x"))));

        String conflict = BusinessConfigValidator.menuConflictTrigger(scene, "menu_section");

        assertEquals("button.plus.short_press", conflict);
        assertFalse(BusinessConfigValidator.validateAgainstView(scene, "menu_section").ok());
    }

    @Test
    @DisplayName("同一规则组配上非菜单视图不冲突")
    void menuNativeKeyIsFineOutsideMenuView() {
        BusinessScene scene = new BusinessScene("metrics-scene", List.of(
                physical("button.plus.short_press", report("rt_x"))));

        assertNull(BusinessConfigValidator.menuConflictTrigger(scene, "metrics_section"));
        assertTrue(BusinessConfigValidator.validateAgainstView(scene, "metrics_section").ok());
    }

    // ── 下发前的 wire 形态 ──────────────────────────────────────────────────

    @Test
    @DisplayName("本地页面预载使用 page pack，规则使用 bindings/trigger/steps/name/body 词汇")
    void wireBodyMatchesTerminalVocabulary() {
        BusinessConfig config = config(new BusinessScene("dashboard", List.of(
                physical("button.pwr.short_press",
                        ResponseStep.of("audio.capture.toggle"),
                        ResponseStep.of("feedback.rgb.set", Map.of("r", 0, "g", 96, "b", 255))),
                platform("pt_abc123", report("rt_def456")))));

        // 本地页面预载已落地：完整 page pack 同时下发修订、页面目录、初始页和规则组。
        BusinessPage page = new BusinessPage("home", "dashboard", null,
                Map.of("type", "text_section", "text", "Ready"), Map.of());
        config = new BusinessConfig(config.deviceId(), config.configVersion(), config.scenes(),
                List.of(page), "home");
        Map<String, Object> body = config.toWireBody();

        assertEquals(java.util.Set.of("revision", "pages", "initial_page_id", "scenes"), body.keySet(),
                "页面预载使用完整 page pack 下发形态");
        assertTrue(body.get("revision") instanceof String revision && !revision.isBlank());
        assertEquals(List.of(page.toWire()), body.get("pages"));
        assertEquals("home", body.get("initial_page_id"));
        List<?> scenes = (List<?>) body.get("scenes");
        Map<?, ?> scene = (Map<?, ?>) scenes.get(0);
        assertEquals(java.util.Set.of("id", "bindings"), scene.keySet());

        List<?> bindings = (List<?>) scene.get("bindings");
        Map<?, ?> physicalBinding = (Map<?, ?>) bindings.get(0);
        assertEquals(java.util.Set.of("trigger", "steps"), physicalBinding.keySet());
        assertEquals("button.pwr.short_press", physicalBinding.get("trigger"));

        Map<?, ?> platformBinding = (Map<?, ?>) bindings.get(1);
        assertEquals("platform.trigger.pt_abc123", platformBinding.get("trigger"),
                "云端触发在 wire 上把 token 编码进 trigger 名");

        List<?> steps = (List<?>) physicalBinding.get("steps");
        Map<?, ?> first = (Map<?, ?>) steps.get(0);
        assertEquals(java.util.Set.of("do", "name"), first.keySet(), "无参数时省略 body");
        Map<?, ?> second = (Map<?, ?>) steps.get(1);
        assertEquals(java.util.Set.of("do", "name", "body"), second.keySet());
        assertEquals("audio.capture.toggle", first.get("name"));
        assertEquals("command", first.get("do"));
        Map<?, ?> emitted = (Map<?, ?>) ((List<?>) platformBinding.get("steps")).get(0);
        assertEquals("emit", emitted.get("do"));
        assertEquals("business.interaction", emitted.get("name"));
    }
}
