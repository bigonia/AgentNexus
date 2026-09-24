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
 * 不能反向要求终端。本类承担那次投影，让 {@code sdui/workflow}、{@code sdui/ui}、
 * 调试域等既有消费者继续读 {@link CapabilitySchemaV2}，而不必各自解析终端原始 JSON。</p>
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

    private TerminalSchemaProjection() {}

    static CapabilitySchemaV2 project(JsonNode commandSchema, JsonNode uiSchema, String board) {
        if (commandSchema == null || !commandSchema.isObject()) {
            return null;
        }
        return new CapabilitySchemaV2(
                text(commandSchema, "protocol_version"),
                text(commandSchema, "schema_version"),
                board,
                triggersOf(commandSchema),
                actionsOf(commandSchema),
                surfaceOf(commandSchema, uiSchema));
    }

    private static List<CapabilitySchemaV2.TriggerSpec> triggersOf(JsonNode commandSchema) {
        List<CapabilitySchemaV2.TriggerSpec> result = new ArrayList<>();
        for (JsonNode trigger : array(commandSchema, "triggers")) {
            if (!trigger.isTextual()) {
                continue;
            }
            String id = normalizeTriggerId(trigger.asText());
            result.add(new CapabilitySchemaV2.TriggerSpec(id, sourceOf(id), true, maxResponsesOf(id)));
        }
        return result;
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
        return value.endsWith(".*") ? value.substring(0, value.length() - 2) : value;
    }

    private static String sourceOf(String triggerId) {
        // 前缀与取值都取自 V2Names：capability 不能反向依赖 business（会成包环），
        // 而这两条事实同时被两侧写入对外产物，必须在协议包里只声明一次。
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
        List<CapabilitySchemaV2.ActionSpec> result = new ArrayList<>();
        // responses：终端本地响应序列里可执行的动作 → usableIn=binding
        for (JsonNode name : array(commandSchema, "responses")) {
            if (name.isTextual()) {
                result.add(new CapabilitySchemaV2.ActionSpec(name.asText(), List.of(), List.of("binding")));
            }
        }
        // requests：平台可下发的请求 → usableIn=request
        for (JsonNode name : array(commandSchema, "requests")) {
            if (name.isTextual()) {
                result.add(new CapabilitySchemaV2.ActionSpec(name.asText(), List.of(), List.of("request")));
            }
        }
        return result;
    }

    private static CapabilitySchemaV2.Surface surfaceOf(JsonNode commandSchema, JsonNode uiSchema) {
        JsonNode commandSurface = commandSchema.get("indexed_surface");
        JsonNode uiSurface = uiSchema == null ? null : uiSchema.get("indexed_surface");
        return new CapabilitySchemaV2.Surface(
                new CapabilitySchemaV2.ScreenSpec(SCREEN_WIDTH, SCREEN_HEIGHT, false),
                uiOf(uiSchema),
                new CapabilitySchemaV2.ImageSpec(maxFrameBytes(commandSurface, uiSurface),
                        maxPaletteColors(commandSurface)),
                new CapabilitySchemaV2.CanvasSpec(resolutions(commandSurface, uiSurface),
                        intList(commandSurface, "bits_per_index"), null),
                new CapabilitySchemaV2.AudioSpec(List.of("pcm_s16le"), AUDIO_SAMPLE_RATE, null));
    }

    private static CapabilitySchemaV2.UiSpec uiOf(JsonNode uiSchema) {
        if (uiSchema == null) {
            return null;
        }
        Set<String> sectionTypes = new LinkedHashSet<>();
        for (JsonNode template : array(uiSchema, "templates")) {
            if (template.isTextual()) {
                sectionTypes.add(template.asText());
            }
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
        JsonNode declared = uiSchema.get("menu_native_input");
        if (declared == null || !declared.isObject()) {
            return Map.of();
        }
        Map<String, String> result = new LinkedHashMap<>();
        declared.fields().forEachRemaining(field -> {
            if (field.getValue().isTextual()) {
                result.put(field.getKey(), field.getValue().asText());
            }
        });
        return result;
    }

    private static Integer maxFrameBytes(JsonNode commandSurface, JsonNode uiSurface) {
        Integer value = integer(commandSurface, "max_frame_bytes");
        return value != null ? value : integer(uiSurface, "max_frame_bytes");
    }

    private static Integer maxPaletteColors(JsonNode surface) {
        int max = 0;
        for (JsonNode size : array(surface, "palette_sizes")) {
            if (size.isInt()) {
                max = Math.max(max, size.asInt());
            }
        }
        return max > 0 ? max : null;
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
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? null : value.asText();
    }

    private static Integer integer(JsonNode node, String field) {
        if (node == null) {
            return null;
        }
        JsonNode value = node.get(field);
        return value != null && value.isInt() ? value.asInt() : null;
    }
}
