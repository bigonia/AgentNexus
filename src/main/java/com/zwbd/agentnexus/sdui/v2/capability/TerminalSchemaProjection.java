package com.zwbd.agentnexus.sdui.v2.capability;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 终端 Schema → 平台能力目录的投影。
 *
 * <p>能力目录的**唯一事实是终端上报的两份 Schema**（[业务构建] R2）：平台目录只能是它的投影，
 * 不能反向要求终端。本类承担那次投影，让编排、运行时与调试域统一读取
 * {@link CapabilitySchemaV2}，而不必各自解析终端原始 JSON。</p>
 *
 * <p>投影中的"常量"来自终端接入指南，不是平台假设：屏幕恒为 128×128 且无触摸（§6）、
 * 音频恒为 {@code pcm_s16le / 22050 / mono}（§7）。{@code board} 不在终端 Schema 里，
 * 由调用方从设备记录补入。</p>
 *
 * <p>动作参数约束**不在**终端 Schema 里（终端只声明动作名清单），因此投影出的 {@code params}
 * 为空；参数级校验属于平台能力契约（M7）。这里不编造取值域。</p>
 */
final class TerminalSchemaProjection {

    private static final int SCREEN_WIDTH = 128;
    private static final int SCREEN_HEIGHT = 128;
    private static final int AUDIO_SAMPLE_RATE = 22050;
    private static final int MAX_EXPANDED_TRIGGERS = 256;

    private TerminalSchemaProjection() {}

    static CapabilitySchemaV2 project(JsonNode commandSchema, JsonNode uiSchema, String board) {
        if (commandSchema == null || !commandSchema.isObject()) {
            return null;
        }
        if (!"lcd085.v3".equals(text(commandSchema, "protocol_version"))
                || !commandSchema.path("commands").isArray()
                || !commandSchema.path("triggers").isArray()
                || !commandSchema.path("binding").isObject()
                || !commandSchema.path("events").isArray()) {
            return null;
        }
        return new CapabilitySchemaV2(
                text(commandSchema, "protocol_version"),
                firstText(commandSchema, "command_schema_version", uiSchema, "ui_schema_version"),
                board,
                triggersOf(commandSchema),
                actionsOf(commandSchema),
                surfaceOf(commandSchema, uiSchema), eventsOf(commandSchema));
    }

    private static List<CapabilitySchemaV2.TriggerSpec> triggersOf(JsonNode commandSchema) {
        Set<String> ids = new LinkedHashSet<>();
        for (JsonNode trigger : array(commandSchema, "triggers")) {
            String declaration = declaredName(trigger);
            if (declaration != null) {
                for (String expanded : expandTriggerPattern(declaration)) {
                    String id = normalizeTriggerId(expanded);
                    if (!id.isBlank()) ids.add(id);
                }
            }
        }
        return ids.stream()
                .map(id -> new CapabilitySchemaV2.TriggerSpec(id, sourceOf(id), true, maxResponsesOf(id)))
                .toList();
    }

    /** Expands the terminal's compact brace alternatives, e.g. {@code button.{pwr|plus}.{down|up}}. */
    private static List<String> expandTriggerPattern(String pattern) {
        if (pattern == null || pattern.isBlank()) {
            return List.of();
        }
        Set<String> expanded = new LinkedHashSet<>();
        for (String alternative : splitAlternatives(pattern)) {
            expandBraces(alternative, expanded, 0);
        }
        return List.copyOf(expanded);
    }

    private static void expandBraces(String pattern, Set<String> output, int depth) {
        if (output.size() >= MAX_EXPANDED_TRIGGERS || depth > 8) {
            return;
        }
        int open = pattern.indexOf('{');
        if (open < 0) {
            if (pattern.indexOf('}') < 0 && !pattern.isBlank()) {
                output.add(pattern.trim());
            }
            return;
        }
        int close = pattern.indexOf('}', open + 1);
        if (close < 0) {
            return;
        }
        String prefix = pattern.substring(0, open);
        String suffix = pattern.substring(close + 1);
        List<String> choices = splitAlternatives(pattern.substring(open + 1, close));
        if (choices.size() < 2) {
            return;
        }
        for (String choice : choices) {
            expandBraces(prefix + choice + suffix, output, depth + 1);
            if (output.size() >= MAX_EXPANDED_TRIGGERS) {
                return;
            }
        }
    }

    private static List<String> splitAlternatives(String expression) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < expression.length(); i++) {
            char current = expression.charAt(i);
            if (current == '{') {
                depth++;
            } else if (current == '}') {
                depth--;
                if (depth < 0) {
                    return List.of();
                }
            } else if (current == '|' && depth == 0) {
                parts.add(expression.substring(start, i).trim());
                start = i + 1;
            }
        }
        if (depth != 0) {
            return List.of();
        }
        parts.add(expression.substring(start).trim());
        return parts.stream().filter(part -> !part.isEmpty()).toList();
    }

    /**
     * 终端把云端触发声明为 {@code platform.trigger.*}，而平台内部的逻辑 triggerId 是
     * {@code platform.trigger}（token 另存，wire 上再合成为 {@code platform.trigger.<token>}）。
     *
     * <p>在投影边界一次性剥掉通配后缀，而不是让下游按前缀模糊匹配：能力查询是精确 id 查表
     * （{@code CapabilitySchemaV2.trigger}），留两个形态必然有人只认其中一个。</p>
     */
    private static String normalizeTriggerId(String id) {
        String value = id == null ? "" : id.trim();
        if (value.equals("menu.select.<id>")) return "menu.select";
        return value.endsWith(".*") ? value.substring(0, value.length() - 2) : value;
    }

    private static String sourceOf(String triggerId) {
        // 前缀与取值都取自 V2Names：capability 不能反向依赖 business（会成包环），
        // 而这两条事实同时被两侧写入对外产物，必须在协议包里只声明一次。
        if (triggerId.startsWith("menu.select")) return "menu";
        String platformPrefix = V2Names.TRIGGER_PLATFORM_PREFIX;
        return triggerId.equals(platformPrefix) || triggerId.startsWith(platformPrefix + ".")
                ? V2Names.TRIGGER_SOURCE_PLATFORM
                : V2Names.TRIGGER_SOURCE_PHYSICAL;
    }

    /**
     * 单个 binding 允许 1～4 个 response（指南 §5.1）。
     *
     * <p>菜单原生按键与规则的冲突（§5.2）**不在这里表达**：它取决于"当前视图是不是
     * {@code menu_section}"这一层关系，而不是某个 trigger 的固有属性 —— 同一个
     * {@code button.plus.short_press} 在 metrics 场景下完全合法。按 trigger 维度标成不可配置会
     * 误杀全部合法用法，冲突检查必须发生在视图与规则组相遇的地方。</p>
     */
    private static int maxResponsesOf(String triggerId) {
        return 4;
    }

    private static List<CapabilitySchemaV2.ActionSpec> actionsOf(JsonNode commandSchema) {
        List<CapabilitySchemaV2.ActionSpec> commands = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (JsonNode command : array(commandSchema, "commands")) {
            String name = declaredName(command);
            if (name == null || !seen.add(name) || !command.path("invocable_from").isArray()) {
                throw new IllegalArgumentException("invalid v3 command declaration: " + name);
            }
            List<String> sources = new ArrayList<>();
            command.path("invocable_from").forEach(source -> {
                String value = source.asText();
                if (!"request".equals(value) && !"binding".equals(value)) {
                    throw new IllegalArgumentException("invalid invocable_from: " + value);
                }
                if (!sources.contains(value)) sources.add(value);
            });
            if (!sources.contains("request")) {
                throw new IllegalArgumentException("v3 command must be requestable: " + name);
            }
            commands.add(new CapabilitySchemaV2.ActionSpec(name, List.of(), List.copyOf(sources)));
        }
        return List.copyOf(commands);
    }

    private static List<String> eventsOf(JsonNode commandSchema) {
        List<String> events = new ArrayList<>();
        for (String field : List.of("events", "sd_events")) {
            for (JsonNode event : array(commandSchema, field)) {
                String name = declaredName(event);
                if (name != null && !events.contains(name)) events.add(name);
            }
        }
        return List.copyOf(events);
    }

    private static String declaredName(JsonNode value) {
        if (value == null) {
            return null;
        }
        if (value.isTextual()) {
            return value.asText();
        }
        return value.isObject() ? text(value, "name") : null;
    }

    private static CapabilitySchemaV2.Surface surfaceOf(JsonNode commandSchema, JsonNode uiSchema) {
        JsonNode commandSurface = commandSchema.get("indexed_surface");
        JsonNode uiSurface = uiSchema == null ? null : uiSchema.get("indexed_surface");
        return new CapabilitySchemaV2.Surface(
                new CapabilitySchemaV2.ScreenSpec(SCREEN_WIDTH, SCREEN_HEIGHT, false),
                uiOf(uiSchema),
                new CapabilitySchemaV2.ImageSpec(uiSchema == null ? null : integer(uiSchema.get("encoded_image"), "max_file_bytes")),
                new CapabilitySchemaV2.CanvasSpec(resolutions(commandSurface, uiSurface),
                        firstNonEmpty(intList(commandSurface, "bits_per_index"),
                                intList(uiSurface, "bits_per_index"))),
                new CapabilitySchemaV2.AudioSpec(List.of("pcm_s16le"), AUDIO_SAMPLE_RATE, null));
    }

    private static CapabilitySchemaV2.UiSpec uiOf(JsonNode uiSchema) {
        if (uiSchema == null) {
            return null;
        }
        Set<String> sectionTypes = new LinkedHashSet<>();
        for (JsonNode template : array(uiSchema, "templates")) {
            String type = templateType(template);
            if (type != null) {
                sectionTypes.add(type);
            }
        }
        // Keep failed declarations visible for editing; runtime status controls actual invocation.
        for (JsonNode section : array(uiSchema, "custom_sections")) {
            String type = templateType(section);
            if (type != null && type.startsWith("custom.")) sectionTypes.add(type);
        }
        Set<String> viewModes = new LinkedHashSet<>();
        JsonNode primaryView = uiSchema.get("primary_view");
        if (primaryView != null) {
            for (JsonNode mode : array(primaryView, "modes")) {
                if (mode.isTextual()) {
                    viewModes.add(mode.asText());
                }
            }
        }
        return new CapabilitySchemaV2.UiSpec(new ArrayList<>(sectionTypes), new ArrayList<>(viewModes),
                menuNativeInputOf(uiSchema));
    }

    /**
     * 终端声明的"菜单类模板自己消费哪些按键"（{@code menu_native_input}）。
     *
     * <p>它是**已经存在于终端 Schema 里、平台过去却丢掉**的一项：丢掉它之后，"哪些按键不能绑规则"
     * 只能靠平台侧硬编码一份名单，而终端一改按键布局，平台就会把一条必然被拒的配置判成合法
     * （现象是部署失败，终端只回一个笼统的 {@code ui_rule_conflict}）。</p>
     */
    private static Map<String, String> menuNativeInputOf(JsonNode uiSchema) {
        Map<String, String> result = new LinkedHashMap<>();
        for (JsonNode template : array(uiSchema, "templates")) {
            if (!"menu_section".equals(templateType(template))) {
                continue;
            }
            JsonNode declared = template.get("native_input");
            if (declared != null && declared.isObject()) {
                declared.fields().forEachRemaining(field -> {
                    if (field.getValue().isTextual()) {
                        result.put(field.getKey(), field.getValue().asText());
                    }
                });
            }
        }
        return result;
    }

    private static String templateType(JsonNode template) {
        if (template != null && template.isTextual()) {
            return template.asText();
        }
        return template != null && template.isObject() ? text(template, "type") : null;
    }

    private static List<Integer> firstNonEmpty(List<Integer> first, List<Integer> second) {
        return first.isEmpty() ? second : first;
    }

    private static List<String> resolutions(JsonNode commandSurface, JsonNode uiSurface) {
        List<Integer> sizes = intList(commandSurface, "sizes");
        if (sizes.isEmpty()) {
            sizes = intList(uiSurface, "sizes");
        }
        List<String> result = new ArrayList<>();
        for (Integer size : sizes) {
            result.add(size + "x" + size);
        }
        return result;
    }

    private static List<Integer> intList(JsonNode node, String field) {
        List<Integer> result = new ArrayList<>();
        for (JsonNode value : array(node, field)) {
            if (value.isInt()) {
                result.add(value.asInt());
            }
        }
        return result;
    }

    private static Iterable<JsonNode> array(JsonNode node, String field) {
        if (node == null) {
            return List.of();
        }
        JsonNode value = node.get(field);
        return value != null && value.isArray() ? value : List.of();
    }

    private static String text(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static String firstText(JsonNode primary, String primaryField, JsonNode fallback, String fallbackField) {
        String value = text(primary, primaryField);
        return value == null ? text(fallback, fallbackField) : value;
    }

    private static Integer integer(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        return value != null && value.isInt() ? value.asInt() : null;
    }
}
