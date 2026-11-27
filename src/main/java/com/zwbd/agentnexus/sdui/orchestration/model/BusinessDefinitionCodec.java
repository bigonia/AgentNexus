package com.zwbd.agentnexus.sdui.orchestration.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 环节模型与配置 JSON 之间的编解码。
 *
 * <p>JSON 形态以 [业务模型](../../../../../../../../docs/sdui/BUSINESS_MODEL.md) §14 的完整样例为准。
 * **必须无损往返**：落库（定义的 {@code definition} 列）、导出一份配置、编辑器读写全部依赖它，
 * 因此 {@code toMap(fromMap(x))} 与 {@code fromMap(toMap(x))} 都要还原同一个对象。</p>
 *
 * <p>配置文件里"看不到 token、看不到切分痕迹"（§14 开头）：本编解码器也不产生它们——
 * 它们是平台按动作类型与触发器类型自动处理的产物，不属于业务定义。</p>
 */
public final class BusinessDefinitionCodec {

    private static final String FIELD_ID = "id";
    private static final String FIELD_NAME = "name";
    private static final String FIELD_DESCRIPTION = "description";
    private static final String FIELD_DEVICES = "devices";
    private static final String FIELD_UIS = "uis";
    private static final String FIELD_FLOWS = "flows";
    private static final String FIELD_MIRROR = "mirror";

    private static final String FIELD_KEY = "key";
    private static final String FIELD_OWNER = "owner";
    private static final String FIELD_TEMPLATE = "template";
    private static final String FIELD_FIELDS = "fields";

    private static final String FIELD_ENTRY = "entry";
    private static final String FIELD_KIND = "kind";
    private static final String FIELD_UI = "ui";
    private static final String FIELD_INTERACTION = "interaction";
    private static final String FIELD_VALUES = "values";
    private static final String FIELD_VALUE_DESCRIPTIONS = "valueDescriptions";

    private static final String FIELD_STEPS = "steps";
    private static final String FIELD_TARGET = "target";
    private static final String FIELD_ACTION = "action";
    private static final String FIELD_WITH = "with";
    private static final String FIELD_PRODUCES = "produces";
    private static final String FIELD_BIND = "bind";

    private BusinessDefinitionCodec() {
    }

    // ── 模型 → 配置 ──────────────────────────────────────────────────────────

    public static Map<String, Object> toMap(BusinessDefinition definition) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put(FIELD_ID, definition.id());
        root.put(FIELD_NAME, definition.name());
        root.put(FIELD_DESCRIPTION, definition.description());

        Map<String, Object> devices = new LinkedHashMap<>();
        if (definition.devices().declaresLocal()) {
            devices.put(DeviceRole.LOCAL.id(), new LinkedHashMap<String, Object>());
        }
        if (definition.devices().declaresTarget()) {
            devices.put(DeviceRole.TARGET.id(), new LinkedHashMap<String, Object>());
        }
        root.put(FIELD_DEVICES, devices);

        List<Object> uis = new ArrayList<>();
        for (UiResource resource : definition.uis()) {
            Map<String, Object> ui = new LinkedHashMap<>();
            ui.put(FIELD_KEY, resource.key());
            ui.put(FIELD_OWNER, resource.owner().id());
            ui.put(FIELD_TEMPLATE, resource.template());
            ui.put(FIELD_FIELDS, new LinkedHashMap<>(resource.fields()));
            uis.add(ui);
        }
        root.put(FIELD_UIS, uis);

        List<Object> flows = new ArrayList<>();
        for (Flow flow : definition.flows()) {
            flows.add(toFlowMap(flow));
        }
        root.put(FIELD_FLOWS, flows);

        root.put(FIELD_MIRROR, definition.mirror());
        return root;
    }

    private static Map<String, Object> toFlowMap(Flow flow) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put(FIELD_KEY, flow.key());
        if (flow.entry() != null) {
            node.put(FIELD_ENTRY, toEntryMap(flow.entry()));
        }
        List<Object> steps = new ArrayList<>();
        for (FlowStep step : flow.steps()) {
            steps.add(toStepMap(step));
        }
        node.put(FIELD_STEPS, steps);
        return node;
    }

    private static Map<String, Object> toEntryMap(FlowEntry entry) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put(FIELD_KIND, entry.kind().id());
        if (entry.isDevice()) {
            node.put(FIELD_UI, entry.ui());
            node.put(FIELD_INTERACTION, entry.interaction());
        } else if (entry.isExternal()) {
            node.put(FIELD_NAME, entry.name());
            // 写下的原始类型名原样落库：无损往返要求"写错的定义也存得下来"，
            // 类型解析推迟到 FlowEntry.valueTypes()，由 M4 校验报出哪一格写错了
            Map<String, Object> values = new LinkedHashMap<>();
            entry.values().forEach(values::put);
            node.put(FIELD_VALUES, values);
            if (!entry.valueDescriptions().isEmpty()) node.put(FIELD_VALUE_DESCRIPTIONS, entry.valueDescriptions());
        }
        return node;
    }

    private static Map<String, Object> toStepMap(FlowStep step) {
        Map<String, Object> node = new LinkedHashMap<>();
        if (step.target() != null) {
            node.put(FIELD_TARGET, step.target().id());
        }
        node.put(FIELD_ACTION, step.action());

        if (!step.with().isEmpty()) {
            Map<String, Object> with = new LinkedHashMap<>();
            step.with().forEach((param, argument) -> with.put(param, argument.raw()));
            node.put(FIELD_WITH, with);
        }
        if (!step.produces().isEmpty()) {
            Map<String, Object> produces = new LinkedHashMap<>();
            step.produces().forEach((slot, reference) -> produces.put(slot, reference.wire()));
            node.put(FIELD_PRODUCES, produces);
        }
        if (step.isUiShow()) {
            node.put(FIELD_UI, step.ui());
            if (!step.bind().isEmpty()) {
                Map<String, Object> bind = new LinkedHashMap<>();
                step.bind().forEach((field, reference) -> bind.put(field, reference.raw()));
                node.put(FIELD_BIND, bind);
            }
        }
        return node;
    }

    // ── 配置 → 模型 ──────────────────────────────────────────────────────────

    public static BusinessDefinition fromMap(Map<String, Object> config) {
        if (config == null) {
            throw new IllegalArgumentException("业务定义不能为空");
        }
        String id = string(config.get(FIELD_ID));
        String name = string(config.get(FIELD_NAME));
        String description = string(config.get(FIELD_DESCRIPTION));
        DeviceSlots devices = readDevices(config.get(FIELD_DEVICES));

        List<UiResource> uis = new ArrayList<>();
        for (Object item : list(config.get(FIELD_UIS))) {
            uis.add(readUi(asMap(item)));
        }

        List<Flow> flows = new ArrayList<>();
        for (Object item : list(config.get(FIELD_FLOWS))) {
            flows.add(readFlow(asMap(item)));
        }

        Object rawMirror = config.get(FIELD_MIRROR);
        if (rawMirror != null && !(rawMirror instanceof Boolean)) {
            throw new IllegalArgumentException("业务定义 mirror 字段必须是 boolean");
        }
        boolean mirror = Boolean.TRUE.equals(rawMirror);
        return new BusinessDefinition(id, name, description, devices, uis, flows, mirror);
    }

    private static DeviceSlots readDevices(Object raw) {
        Map<String, Object> devices = asMap(raw);
        devices.forEach((slot, declaration) -> {
            if (!DeviceRole.LOCAL.id().equals(slot) && !DeviceRole.TARGET.id().equals(slot)) {
                throw new IllegalArgumentException("业务定义设备槽位无法识别: " + slot);
            }
            Map<String, Object> details = asMap(declaration);
            if (!details.isEmpty()) {
                throw new IllegalArgumentException("业务定义设备槽位声明目前必须为空对象: " + slot);
            }
        });
        // "local": {} 这种空对象也要算"声明了"，所以判 key 是否存在而不是判内容
        return DeviceSlots.of(devices.containsKey(DeviceRole.LOCAL.id()),
                devices.containsKey(DeviceRole.TARGET.id()));
    }

    private static UiResource readUi(Map<String, Object> node) {
        return new UiResource(
                string(node.get(FIELD_KEY)),
                DeviceRole.fromId(string(node.get(FIELD_OWNER))),
                string(node.get(FIELD_TEMPLATE)),
                new LinkedHashMap<>(asMap(node.get(FIELD_FIELDS))));
    }

    private static Flow readFlow(Map<String, Object> node) {
        String key = string(node.get(FIELD_KEY));
        FlowEntry entry = node.containsKey(FIELD_ENTRY) ? readEntry(asMap(node.get(FIELD_ENTRY))) : null;
        List<FlowStep> steps = new ArrayList<>();
        for (Object item : list(node.get(FIELD_STEPS))) {
            steps.add(readStep(asMap(item)));
        }
        return new Flow(key, entry, steps);
    }

    private static FlowEntry readEntry(Map<String, Object> node) {
        TriggerKind kind = TriggerKind.fromId(string(node.get(FIELD_KIND)));
        if (kind == TriggerKind.INITIALIZATION) return FlowEntry.initialization();
        if (kind == TriggerKind.DEVICE) {
            return FlowEntry.device(string(node.get(FIELD_UI)), string(node.get(FIELD_INTERACTION)));
        }
        Map<String, String> values = new LinkedHashMap<>();
        asMap(node.get(FIELD_VALUES)).forEach((valueName, typeName) ->
                // 原始类型名原样保留（含写错的），解析与报错都归 M4 的值名字空间
                values.put(valueName, string(typeName)));
        Map<String, String> descriptions = new LinkedHashMap<>();
        asMap(node.get(FIELD_VALUE_DESCRIPTIONS)).forEach((valueName, description) ->
                descriptions.put(valueName, string(description)));
        return FlowEntry.external(string(node.get(FIELD_NAME)), values, descriptions);
    }

    private static FlowStep readStep(Map<String, Object> node) {
        DeviceRole target = node.containsKey(FIELD_TARGET)
                ? DeviceRole.fromId(string(node.get(FIELD_TARGET)))
                : null;
        String action = string(node.get(FIELD_ACTION));

        Map<String, ValueArgument> with = new LinkedHashMap<>();
        asMap(node.get(FIELD_WITH)).forEach((param, raw) -> with.put(param, ValueArgument.of(raw)));

        Map<String, ValueReference> produces = new LinkedHashMap<>();
        asMap(node.get(FIELD_PRODUCES)).forEach((slot, raw) -> {
            ValueReference reference = ValueReference.parse(string(raw));
            if (reference == null) {
                throw new IllegalArgumentException("业务定义 produces 引用无效: " + slot + "=" + raw);
            }
            produces.put(slot, reference);
        });

        String ui = node.containsKey(FIELD_UI) ? string(node.get(FIELD_UI)) : null;
        Map<String, ValueArgument> bind = new LinkedHashMap<>();
        asMap(node.get(FIELD_BIND)).forEach((field, raw) -> bind.put(field, ValueArgument.of(raw)));

        return new FlowStep(target, action, with, produces, ui, bind);
    }

    // ── 小工具 ───────────────────────────────────────────────────────────────

    private static String string(Object value) {
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw new IllegalArgumentException("业务定义文本字段必须是 string");
    }

    private static Map<String, Object> asMap(Object raw) {
        if (raw == null) {
            return new LinkedHashMap<>();
        }
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("业务定义对象字段必须是 JSON object");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        map.forEach((key, value) -> {
            if (!(key instanceof String)) {
                throw new IllegalArgumentException("业务定义对象字段名必须是字符串");
            }
            result.put((String) key, value);
        });
        return result;
    }

    private static List<?> list(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> items)) {
            throw new IllegalArgumentException("业务定义数组字段必须是 JSON array");
        }
        return items;
    }
}
