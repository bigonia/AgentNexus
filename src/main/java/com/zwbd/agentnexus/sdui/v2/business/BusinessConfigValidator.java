package com.zwbd.agentnexus.sdui.v2.business;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 业务配置校验器。
 *
 * <p>04_PROTOCOL_MODEL.md §4 要求平台侧在执行动作前校验能力约束；01_INTERACTION_MODEL.md §6.2 要求
 * 终端"先完整解析和校验，再原子替换"。平台侧必须在**下发之前**做同等校验，否则终端会拒绝而配置
 * 已被平台记为生效，形成漂移。</p>
 *
 * <p>校验失败整体拒绝，不部分应用。</p>
 */
@Slf4j
@Component
public class BusinessConfigValidator {

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();
    private final V2ProtocolProperties properties;

    public BusinessConfigValidator(V2ProtocolProperties properties) {
        this.properties = properties;
    }

    /**
     * 完整校验。
     *
     * <p>校验维度按终端的实际索引方式组织：**规则组内**的 trigger 唯一、**全局**的 token 唯一、
     * scene 数量按整份配置计数。上一条（trigger 全局唯一）是旧模型的残留——终端只在"激活组"这一个
     * 作用域内匹配 trigger，两个规则组各绑一次 {@code button.pwr.short_press} 完全合法，
     * 也是"同一按键在不同界面下做不同事"的实现方式。</p>
     *
     * @param schema 设备当前生效的能力 Schema；为 null 时只做结构校验（设备能力尚未同步）
     */
    public ValidationResult validate(CapabilitySchemaV2 schema, BusinessConfig config) {
        List<String> errors = new ArrayList<>();
        if (config == null) {
            return ValidationResult.failed(List.of("config 为空"));
        }

        List<BusinessScene> scenes = config.scenes();
        if (scenes.size() > properties.getMaxScenes()) {
            errors.add("规则组数量 " + scenes.size() + " 超过上限 " + properties.getMaxScenes());
        }

        Set<String> seenSceneIds = new HashSet<>();
        Set<String> seenTokens = new HashSet<>();

        for (int s = 0; s < scenes.size(); s++) {
            BusinessScene scene = scenes.get(s);
            String scenePath = "scenes[" + s + "]";

            String sceneId = scene.id();
            boolean sceneIdOk = validateSceneId(sceneId, scenePath, seenSceneIds, errors);
            String pathBase = sceneIdOk ? scenePath : scenePath + "(id=" + sceneId + ")";

            List<TriggerBinding> bindings = scene.bindings();
            if (bindings.size() > properties.getMaxBindingsPerScene()) {
                errors.add(pathBase + ".bindings 数量 " + bindings.size()
                        + " 超过上限 " + properties.getMaxBindingsPerScene());
            }

            // trigger 的作用域是规则组，不是整份配置
            Set<String> seenTriggersInScene = new HashSet<>();
            for (int i = 0; i < bindings.size(); i++) {
                TriggerBinding binding = bindings.get(i);
                validateBinding(schema, binding, pathBase + ".bindings[" + i + "]",
                        seenTriggersInScene, seenTokens, errors);
            }
        }

        validatePages(config, errors);
        if (errors.isEmpty()) {
            return ValidationResult.passed();
        }
        log.warn("业务配置校验失败: device={}, scenes={}, errors={}", config.deviceId(), scenes.size(), errors);
        return ValidationResult.failed(errors);
    }

    private void validatePages(BusinessConfig config, List<String> errors) {
        Map<String, BusinessPage> pages = new java.util.LinkedHashMap<>();
        if (config.pages().size() > 16) errors.add("页面数量超过终端上限16");
        for (BusinessPage page : config.pages()) {
            if (page.pageId() == null || !page.pageId().matches("[A-Za-z0-9_-]{1,64}")) { errors.add("页面 ID 无效"); continue; }
            if (pages.putIfAbsent(page.pageId(), page) != null) errors.add("页面 ID 重复：" + page.pageId());
            if (page.sceneId() != null && !config.hasScene(page.sceneId())) errors.add("页面引用不存在的规则组：" + page.pageId());
            try {
                if (!LocalPageLayout.NATIVE.contains(page.body().get("type"))) throw new IllegalArgumentException("只支持原生模板");
                Map<String, Object> resolved = LocalPageLayout.resolve(page, page.values());
                LocalPageLayout.validate(resolved);
                if (!LocalPageLayout.valuesFor(page, resolved).keySet().equals(page.values().keySet())) throw new IllegalArgumentException("页面变量未全部引用");
                if (JSON.writeValueAsBytes(page.body()).length > 2048)
                    errors.add("页面 body 超过2048字节：" + page.pageId());
                for (var value : page.values().entrySet()) if (!value.getKey().matches("[A-Za-z0-9_-]{1,64}")
                        || value.getValue().getBytes(StandardCharsets.UTF_8).length > 240) errors.add("页面变量不符合终端限制");
                BusinessScene rules = config.findScene(page.sceneId());
                String conflict = menuConflictTrigger(rules, resolved.get("type").toString());
                if (conflict != null) errors.add("菜单与原生按键冲突：" + conflict);
                if ("menu_section".equals(resolved.get("type"))) for (Object raw : (List<?>) resolved.get("items")) {
                    String token = (String) ((Map<?, ?>) raw).get("token");
                    if (token.startsWith("local:") && (rules == null || rules.bindings().stream()
                            .noneMatch(binding -> ("menu.select." + token.substring(6)).equals(binding.wireTrigger()))))
                        errors.add("菜单引用不存在的本地动作：" + page.pageId());
                }
            } catch (Exception invalid) { errors.add("页面 " + page.pageId() + "：" + invalid.getMessage()); }
        }
        if (config.pages().isEmpty() ? config.initialPageId() != null : !pages.containsKey(config.initialPageId())) errors.add("初始页面不在页面目录中");
        for (BusinessPage page : pages.values()) {
            Set<String> visited = new HashSet<>();
            BusinessPage cursor = page;
            while (cursor != null && cursor.backPageId() != null) {
                if (!visited.add(cursor.pageId())) { errors.add("父页关系存在循环：" + page.pageId()); break; }
                cursor = pages.get(cursor.backPageId());
                if (cursor == null) errors.add("父页面不存在：" + page.pageId());
            }
        }
        config.triggers().stream().flatMap(binding -> binding.responses().stream()).filter(step -> ResponseStep.PAGE.equals(step.action()))
                .filter(step -> !pages.containsKey(step.params().get("page_id"))).forEach(step -> errors.add("本地切页目标不存在：" + step.params().get("page_id")));
        config.triggers().stream().flatMap(binding -> binding.responses().stream())
                .filter(step -> "resource.consume".equals(step.action()) && step.params().containsKey("page_id"))
                .filter(step -> !pages.containsKey(step.params().get("page_id")))
                .forEach(step -> errors.add("资源消费目标页面不存在：" + step.params().get("page_id")));
        try {
            if (JSON.writeValueAsBytes(config.toWireBody()).length > 8192) errors.add("整机页面与规则包超过8192字节");
        } catch (Exception error) { errors.add("页面包无法序列化"); }
    }

    /**
     * 校验 {@code scene.id}：非空、UTF-8 字节数 1～上限、整份配置内不可重复。
     *
     * <p>按**字节**而不是字符数判断上限：终端按 wire 字节预算，全中文 id 在字符数上看起来合规但
     * 会超出终端限制，属于典型的"平台放行、终端拒绝"漂移。</p>
     */
    private boolean validateSceneId(String sceneId, String path, Set<String> seen, List<String> errors) {
        if (sceneId == null || sceneId.isBlank()) {
            errors.add(path + ".id 不能为空");
            return false;
        }
        int bytes = sceneId.getBytes(StandardCharsets.UTF_8).length;
        if (bytes > properties.getMaxSceneIdBytes()) {
            errors.add(path + ".id 字节数 " + bytes + " 超过上限 " + properties.getMaxSceneIdBytes());
        }
        if (!seen.add(sceneId)) {
            errors.add(path + ".id 在本配置内重复: " + sceneId);
        }
        return true;
    }

    private void validateBinding(CapabilitySchemaV2 schema, TriggerBinding binding, String path,
                                 Set<String> seenTriggersInScene, Set<String> seenTokens, List<String> errors) {
        if (binding.triggerId() == null || binding.triggerId().isBlank()) {
            errors.add(path + ".triggerId 不能为空");
            return;
        }

        TriggerSource source = binding.source() != null
                ? binding.source()
                : TriggerSource.infer(binding.triggerId());
        if (source == null) {
            errors.add(path + ".source 无法识别，且 triggerId 前缀不匹配任何已知来源: " + binding.triggerId());
        } else if (source == TriggerSource.PLATFORM) {
            String token = binding.token();
            if (token == null || token.isBlank()) {
                errors.add(path + ".token 云端 Trigger 必须携带 token");
            } else {
                if (token.length() > properties.getMaxTokenLength()) {
                    errors.add(path + ".token 长度 " + token.length()
                            + " 超过上限 " + properties.getMaxTokenLength());
                }
                // token 是平台 business.trigger 的查找键，作用域是设备而非规则组；
                // 两个规则组用同一 token 会让 sceneIdOfToken 二义，因此保持全局唯一。
                if (!seenTokens.add(token)) {
                    errors.add(path + ".token 在本配置内重复: " + token);
                }
            }
        } else if (binding.token() != null && !binding.token().isBlank()) {
            errors.add(path + ".token 物理 Trigger 不应携带 token");
        }

        // 终端按 wire 上的 trigger 名去重，因此以合成后的名字为准
        String wireTrigger = binding.wireTrigger();
        if (!seenTriggersInScene.add(wireTrigger)) {
            errors.add(path + ".trigger 在本规则组内重复: " + wireTrigger);
        }

        validateResponses(schema, binding, path, errors);
    }

    private void validateResponses(CapabilitySchemaV2 schema, TriggerBinding binding, String path, List<String> errors) {
        List<ResponseStep> responses = binding.responses();
        if (binding.reportAfter()) {
            if (responses.stream().anyMatch(step -> V2Names.ACTION_PLATFORM_REPORT.equals(step.action())))
                errors.add(path + " report_after 与显式 emit 互斥");
            if (binding.reportToken() == null || binding.reportToken().isBlank()
                    || binding.reportToken().getBytes(StandardCharsets.UTF_8).length > TriggerBinding.REPORT_TOKEN_MAX_BYTES)
                errors.add(path + " report_token 必须为1～95字节");
        } else if (binding.reportToken() != null) errors.add(path + " report_token 需要 report_after");
        if (responses.size() < ResponseStep.MIN_PER_BINDING && !binding.reportAfter()) {
            errors.add(path + ".steps 不能为空（终端要求 1～"
                    + ResponseStep.MAX_PER_BINDING + " 个动作）");
            return;
        }
        if (responses.size() > Math.min(4, properties.getMaxResponsesPerBinding())) {
            errors.add(path + ".steps 数量 " + responses.size()
                    + " 超过上限 " + properties.getMaxResponsesPerBinding());
        }

        int maxResponses = resolveMaxResponses(schema, binding);
        if (maxResponses > 0 && responses.size() > maxResponses) {
            errors.add(path + ".steps 数量 " + responses.size()
                    + " 超过终端为该 Trigger 声明的上限 " + maxResponses);
        }

        if (schema == null) {
            return;
        }

        CapabilitySchemaV2.TriggerSpec triggerSpec = schema.trigger(binding.triggerId());
        if (triggerSpec == null && binding.source() == TriggerSource.MENU) triggerSpec = schema.trigger("menu.select");
        if (binding.source() == TriggerSource.MENU && !binding.triggerId().matches("menu\\.select\\.[A-Za-z0-9_-]{1,48}"))
            errors.add(path + " 菜单动作标识无效");
        if (binding.wireTrigger().getBytes(StandardCharsets.UTF_8).length > 63) errors.add(path + " trigger 超过63字节");
        if (triggerSpec == null) {
            errors.add(path + ".triggerId 不在设备能力 Schema 中: " + binding.triggerId());
        } else if (!triggerSpec.configurable()) {
            errors.add(path + ".triggerId 该 Trigger 不允许配置: " + binding.triggerId());
        }

        for (int i = 0; i < responses.size(); i++) {
            validateStep(schema, responses.get(i), path + ".steps[" + i + "]", errors);
        }
    }

    private void validateStep(CapabilitySchemaV2 schema, ResponseStep step, String path, List<String> errors) {
        String action = step.action();
        if (action == null || action.isBlank()) {
            errors.add(path + ".action 不能为空");
            return;
        }
        if (ResponseStep.PAGE.equals(action)) {
            if (!(step.params().get("page_id") instanceof String id) || !id.matches("[A-Za-z0-9_-]{1,64}") || step.params().size() != 1)
                errors.add(path + " page 步骤必须只引用有效 page_id");
            if (schema != null && schema.action(ResponseStep.PAGE) == null) errors.add(path + " 设备未声明本地切页");
            return;
        }
        if ("resource.consume".equals(action)) {
            if (!(step.params().get("sha256") instanceof String hash) || !hash.matches("[0-9a-f]{64}"))
                errors.add(path + " 消费资源必须引用冻结 sha256");
            for (String key : List.of("wait", "loop"))
                if (step.params().containsKey(key) && !(step.params().get(key) instanceof Boolean))
                    errors.add(path + " 参数 " + key + " 必须为布尔值");
            if (step.params().containsKey("volume")) {
                Integer volume = asInt(step.params().get("volume"));
                if (volume == null || volume < 0 || volume > 100) errors.add(path + " 音量必须为0～100");
            }
        }
        // business.interaction 是 do:emit 事件，终端能力 Schema 中未必声明为可绑定动作
        if (V2Names.ACTION_PLATFORM_REPORT.equals(action)) {
            Object token = step.params().get("token");
            if (token == null || String.valueOf(token).isBlank()) {
                errors.add(path + " business.interaction 必须携带 token");
            } else {
                int bytes = String.valueOf(token).getBytes(StandardCharsets.UTF_8).length;
                if (bytes > TriggerBinding.REPORT_TOKEN_MAX_BYTES) {
                    errors.add(path + " token 字节数 " + bytes
                            + " 超过终端上限 " + TriggerBinding.REPORT_TOKEN_MAX_BYTES);
                }
            }
            return;
        }

        if (schema == null) {
            return;
        }
        CapabilitySchemaV2.ActionSpec actionSpec = schema.action(action);
        if (actionSpec == null) {
            errors.add(path + ".action 不在设备能力 Schema 中: " + action);
            return;
        }
        if (!actionSpec.usableInBinding()) {
            errors.add(path + ".action 不允许用于本地绑定: " + action);
        }
        if ("feedback.rgb.set".equals(action) && step.params().containsKey("mode")) {
            Object mode = step.params().get("mode");
            if (!(mode instanceof String text)
                    || !Set.of("solid", "blink", "breathe", "rainbow", "chase").contains(text)) {
                errors.add(path + " 参数 mode 必须为 solid/blink/breathe/rainbow/chase");
            }
        }
        validateParams(actionSpec, step.params(), path, errors);
    }

    private void validateParams(CapabilitySchemaV2.ActionSpec actionSpec, Map<String, Object> params,
                                String path, List<String> errors) {
        if (actionSpec.params() == null) {
            return;
        }
        for (CapabilitySchemaV2.ParamSpec spec : actionSpec.params()) {
            Object value = params.get(spec.name());
            if (value == null || (value instanceof String s && s.isBlank())) {
                if (spec.required()) {
                    errors.add(path + " 缺少必填参数: " + spec.name());
                }
                continue;
            }
            switch (spec.type()) {
                case "int" -> {
                    Integer intValue = asInt(value);
                    if (intValue == null) {
                        errors.add(path + " 参数 " + spec.name() + " 不是整数: " + value);
                    } else {
                        if (spec.min() != null && intValue < spec.min()) {
                            errors.add(path + " 参数 " + spec.name() + " 小于下限 " + spec.min());
                        }
                        if (spec.max() != null && intValue > spec.max()) {
                            errors.add(path + " 参数 " + spec.name() + " 大于上限 " + spec.max());
                        }
                    }
                }
                case "boolean" -> {
                    if (!(value instanceof Boolean) && !"true".equalsIgnoreCase(String.valueOf(value))
                            && !"false".equalsIgnoreCase(String.valueOf(value))) {
                        errors.add(path + " 参数 " + spec.name() + " 不是布尔值: " + value);
                    }
                }
                case "enum" -> {
                    if (spec.values() != null && !spec.values().contains(String.valueOf(value))) {
                        errors.add(path + " 参数 " + spec.name() + " 不在取值域内: " + value);
                    }
                }
                case "string" -> {
                    if (!(value instanceof String)) {
                        errors.add(path + " 参数 " + spec.name() + " 不是字符串: " + value);
                    }
                }
                case "object" -> {
                    if (!(value instanceof Map) && !(value instanceof JsonNode)) {
                        errors.add(path + " 参数 " + spec.name() + " 不是对象: " + value);
                    }
                }
                case "array" -> {
                    if (!(value instanceof List) && !(value instanceof JsonNode)) {
                        errors.add(path + " 参数 " + spec.name() + " 不是数组: " + value);
                    }
                }
                default -> {
                    // 未知类型不在平台侧强校验范围，交由终端判定
                }
            }
        }
    }

    private int resolveMaxResponses(CapabilitySchemaV2 schema, TriggerBinding binding) {
        if (schema == null) {
            return 0;
        }
        CapabilitySchemaV2.TriggerSpec triggerSpec = schema.trigger(binding.triggerId());
        if (triggerSpec == null || triggerSpec.maxResponses() == null) {
            return 0;
        }
        return triggerSpec.maxResponses();
    }

    // ── 菜单原生按键冲突预检 ─────────────────────────────────────────────────

    /**
     * {@code menu_section} 原生占用的 trigger（终端接入指南 §5.2）。
     *
     * <p>输入优先级为：系统保留操作 &gt; UI 原生交互 &gt; scene 规则。菜单用
     * {@code button.plus.short_press} 切换选项、{@code button.pwr.short_press} 确认选择；
     * 若同一 scene 也绑定其中任一 trigger，终端会整条请求返回 {@code ui_rule_conflict} 并保持原状态。</p>
     */
    private static final List<String> MENU_NATIVE_TRIGGERS =
            List.of("button.plus.short_press", "button.pwr.short_press");

    /** 需要做原生按键冲突预检的 Section 类型。 */
    public static final String MENU_SECTION_TYPE = "menu_section";

    /**
     * 检查"某规则组与某视图类型是否冲突"。
     *
     * <p>平台**必须**在下发前完成与终端相同的检查（指南 §5.2 末句）。放在这里而不是
     * {@code TerminalSchemaProjection} 里，是因为冲突与否取决于"视图类型 × 规则组"这层关系：
     * {@code button.plus.short_press} 在 metrics 视图下完全合法，只有配上 menu 视图才冲突。
     * 按 trigger 维度一刀切标记不可配置会误杀合法用法。</p>
     *
     * @return 冲突的 trigger 名；无冲突返回 {@code null}
     */
    public static String menuConflictTrigger(BusinessScene scene, String sectionType) {
        if (scene == null || !MENU_SECTION_TYPE.equals(sectionType)) {
            return null;
        }
        for (TriggerBinding binding : scene.bindings()) {
            String wireTrigger = binding.wireTrigger();
            if (MENU_NATIVE_TRIGGERS.contains(wireTrigger)) {
                return wireTrigger;
            }
        }
        return null;
    }

    /**
     * 校验"该规则组能否与这次视图一起下发"。
     *
     * @return 通过时返回 {@link ValidationResult#passed()}，否则返回带 {@code ui_rule_conflict} 说明的失败
     */
    public static ValidationResult validateAgainstView(BusinessScene scene, String sectionType) {
        String conflict = menuConflictTrigger(scene, sectionType);
        if (conflict == null) {
            return ValidationResult.passed();
        }
        return ValidationResult.failed(List.of(
                "ui_rule_conflict: 规则组 " + scene.id() + " 绑定了菜单原生按键 " + conflict
                        + "，不能与 " + MENU_SECTION_TYPE + " 视图一起下发"));
    }

    private static Integer asInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        String text = String.valueOf(value).trim();
        try {
            return Integer.valueOf(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 校验结果。失败时携带全部错误，便于一次性修正。 */
    public record ValidationResult(boolean ok, List<String> errors) {

        public static ValidationResult passed() {
            return new ValidationResult(true, List.of());
        }

        public static ValidationResult failed(List<String> errors) {
            return new ValidationResult(false, List.copyOf(errors));
        }

        public String errorSummary() {
            return String.join("; ", errors);
        }
    }
}
