package com.zwbd.agentnexus.sdui.orchestration.plan;

import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import com.zwbd.agentnexus.sdui.orchestration.model.TriggerKind;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerEntry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 冻结部署计划的编解码：把编译结果与运行时步骤固化成版本化 JSON。
 *
 * <h2>为什么是 JSON 而不是模型对象</h2>
 * <p>部署记录跨进程、跨运行周期存活，因此触发器目录、场景草稿、平台步骤与 UI 快照
 * 必须由同一份版本化契约完整编解码，不能拆成多处解释器。</p>
 *
 * <h2>草稿 vs 下发配置</h2>
 * <p>这里固化的是<b>协议无关草稿</b>（token 未注入）。下发时的 token 注入
 * 归运行时适配器，下发成功后由部署服务把含 token 的配置
 * 固化到逐台部署结果。本类只回答"这台设备该收到什么规则、平台该接着做什么"——那是编译的结论，
 * 与"这次真的发出去了什么"（下发）是两层事实。</p>
 *
 * <h2>形状</h2>
 * <pre>
 * { "planVersion": 3, "entries": [...], "initializationFlowKey": "...",
 *   "scenes": [ {"id":"sc-...", "name":"record.start",
 *                "bindings":[ {"triggerKind":"device", "trigger":"button.pwr.short_press",
 *                              "responses":[{"action":"audio.record.start"}]} ]} ],
 *   "platformSteps": [ {"kind":"platform","flowKey":"record.done","stepIndex":1,
 *                       "action":"ai.stt","params":{...},"reason":"..."} ] }
 * </pre>
 */
public final class ScenePlanCodec {

    public static final int PLAN_VERSION = 3;
    private static final java.util.Set<Integer> READABLE_PLAN_VERSIONS = java.util.Set.of(2, PLAN_VERSION);
    private static final String FIELD_PLAN_VERSION = "planVersion";
    private static final String FIELD_ENTRIES = "entries";
    private static final String FIELD_INITIAL_FLOW = "initializationFlowKey";
    private static final String FIELD_FLOW_KEY = "flowKey";
    private static final String FIELD_TRIGGER_NAME = "name";
    private static final String FIELD_TRIGGER_UI = "ui";
    private static final String FIELD_INTERACTION = "interaction";
    private static final String FIELD_VALUES = "values";
    private static final String FIELD_VALUE_DESCRIPTIONS = "valueDescriptions";
    private static final String FIELD_SCENES = "scenes";
    private static final String FIELD_PLATFORM_STEPS = "platformSteps";
    private static final String FIELD_UIS = "uis";
    private static final String FIELD_UI_KEY = "key";
    private static final String FIELD_UI_OWNER = "owner";
    private static final String FIELD_UI_TEMPLATE = "template";
    private static final String FIELD_UI_FIELDS = "fields";
    private static final String FIELD_ID = "id";
    private static final String FIELD_NAME = "name";
    private static final String FIELD_BINDINGS = "bindings";
    private static final String FIELD_TRIGGER = "trigger";
    private static final String FIELD_TRIGGER_KIND = "triggerKind";
    private static final String FIELD_RESPONSES = "responses";
    private static final String FIELD_ACTION = "action";
    private static final String FIELD_PARAMS = "params";
    private static final String FIELD_KIND = "kind";
    private static final String FIELD_STEP_INDEX = "stepIndex";
    private static final String FIELD_REASON = "reason";
    private static final String FIELD_TARGET = "target";
    private static final String FIELD_WITH = "with";
    private static final String FIELD_PRODUCES = "produces";
    private static final String FIELD_UI = "ui";
    private static final String FIELD_BIND = "bind";

    private ScenePlanCodec() {
    }

    public static boolean supports(Map<String, Object> plan) {
        Object rawVersion = plan == null ? null : plan.get(FIELD_PLAN_VERSION);
        if (!(rawVersion instanceof Byte || rawVersion instanceof Short
                || rawVersion instanceof Integer || rawVersion instanceof Long
                || rawVersion instanceof java.math.BigInteger)) {
            return false;
        }
        try {
            return READABLE_PLAN_VERSIONS.contains(new java.math.BigInteger(rawVersion.toString()).intValueExact());
        } catch (NumberFormatException | ArithmeticException e) {
            return false;
        }
    }

    /** Decodes the protocol-neutral scene draft section of a frozen deployment plan. */
    private static List<SceneDraft> scenesOf(Map<String, Object> plan) {
        requireSupported(plan);
        Object rawScenes = plan.get(FIELD_SCENES);
        if (!(rawScenes instanceof List<?> sceneNodes)) {
            throw new IllegalArgumentException("冻结计划 scenes 必须是数组");
        }
        List<SceneDraft> scenes = new ArrayList<>();
        for (Object rawScene : sceneNodes) {
            Map<String, Object> sceneNode = requiredMap(rawScene, "scene");
            String id = requiredString(sceneNode.get(FIELD_ID), "scene.id");
            String name = requiredString(sceneNode.get(FIELD_NAME), "scene.name");
            Object rawBindings = sceneNode.get(FIELD_BINDINGS);
            if (!(rawBindings instanceof List<?> bindingNodes)) {
                throw new IllegalArgumentException("冻结计划 scene.bindings 必须是数组");
            }
            List<SceneDraft.Binding> bindings = new ArrayList<>();
            for (Object rawBinding : bindingNodes) {
                Map<String, Object> bindingNode = requiredMap(rawBinding, "binding");
                String kindValue = requiredString(bindingNode.get(FIELD_TRIGGER_KIND), "binding.triggerKind");
                SceneDraft.TriggerKind kind = switch (kindValue) {
                    case "external" -> SceneDraft.TriggerKind.EXTERNAL;
                    case "device" -> SceneDraft.TriggerKind.DEVICE;
                    default -> throw new IllegalArgumentException("冻结计划触发器类型无法识别: " + kindValue);
                };
                String trigger = requiredString(bindingNode.get(FIELD_TRIGGER), "binding.trigger");
                Object rawResponses = bindingNode.get(FIELD_RESPONSES);
                if (!(rawResponses instanceof List<?> responseNodes)) {
                    throw new IllegalArgumentException("冻结计划 binding.responses 必须是数组");
                }
                List<SceneDraft.Response> responses = new ArrayList<>();
                for (Object rawResponse : responseNodes) {
                    Map<String, Object> responseNode = requiredMap(rawResponse, "response");
                    String action = requiredString(responseNode.get(FIELD_ACTION), "response.action");
                    Object rawParams = responseNode.get(FIELD_PARAMS);
                    Map<String, Object> params = rawParams == null ? Map.of()
                            : requiredMap(rawParams, "response.params");
                    responses.add(new SceneDraft.Response(action, params, responseNode.get("resource") == null ? null
                            : (com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Catalog) com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.of(responseNode.get("resource"))));
                }
                bindings.add(new SceneDraft.Binding(kind, trigger, responses, Boolean.TRUE.equals(bindingNode.get("report_after"))));
            }
            scenes.add(new SceneDraft(id, name, bindings));
        }
        return List.copyOf(scenes);
    }

    /** Decodes and validates the persisted document once into the in-memory runtime model. */
    public static FrozenScenePlan decode(String businessId, Map<String, Object> plan) {
        TriggerCatalog catalog = triggerCatalogOf(businessId, plan);
        List<SceneDraft> scenes = scenesOf(plan);
        List<PlanStep> steps = platformStepsOf(plan);
        List<UiResource> uis = uiListOf(plan);
        validateConsistency(catalog, scenes, steps);
        return new FrozenScenePlan(catalog, scenes, steps, uis);
    }

    private static void validateConsistency(TriggerCatalog catalog, List<SceneDraft> scenes,
                                            List<PlanStep> steps) {
        java.util.Set<String> sceneNames = new java.util.LinkedHashSet<>();
        java.util.Set<String> sceneIds = new java.util.LinkedHashSet<>();
        Map<String, SceneDraft> scenesByName = new LinkedHashMap<>();
        for (SceneDraft scene : scenes) {
            if (!sceneNames.add(scene.name())) {
                throw new IllegalArgumentException("冻结计划包含重复 scene name: " + scene.name());
            }
            if (!sceneIds.add(scene.id())) {
                throw new IllegalArgumentException("冻结计划包含重复 scene id: " + scene.id());
            }
            scenesByName.put(scene.name(), scene);
        }
        for (TriggerEntry entry : catalog.entries()) {
            if (entry.isInitialization()) continue;
            SceneDraft scene = scenesByName.get(entry.flowKey());
            if (!sceneNames.contains(entry.flowKey()) || scene == null) {
                throw new IllegalArgumentException("触发器引用了不存在的冻结场景: " + entry.flowKey());
            }
            SceneDraft.TriggerKind expectedKind = entry.isExternal()
                    ? SceneDraft.TriggerKind.EXTERNAL : SceneDraft.TriggerKind.DEVICE;
            String expectedName = entry.isExternal() ? entry.name() : entry.interaction();
            boolean bindingExists = scene.bindings().stream()
                    .anyMatch(binding -> binding.kind() == expectedKind && expectedName.equals(binding.name()));
            if (!bindingExists) {
                throw new IllegalArgumentException("触发器目录与场景规则不一致: " + entry.flowKey());
            }
        }
        if (!java.util.Objects.equals(catalog.initializationFlowKey(), catalog.entries().stream()
                .filter(TriggerEntry::isInitialization).map(TriggerEntry::flowKey).findFirst().orElse(null))
                || catalog.entries().stream().filter(TriggerEntry::isInitialization).count() > 1) {
            throw new IllegalArgumentException("冻结初始化触发器不一致");
        }
    }

    private static TriggerCatalog triggerCatalogOf(String businessId, Map<String, Object> plan) {
        requireSupported(plan);
        List<?> rawEntries = requiredList(plan.get(FIELD_ENTRIES), FIELD_ENTRIES);
        List<TriggerEntry> entries = new ArrayList<>();
        java.util.Set<String> externalNames = new java.util.LinkedHashSet<>();
        java.util.Set<String> deviceRoutes = new java.util.LinkedHashSet<>();
        for (Object rawEntry : rawEntries) {
            Map<String, Object> node = requiredMap(rawEntry, FIELD_ENTRIES + "[]");
            String kindValue = requiredString(node.get(FIELD_KIND), "entry.kind");
            TriggerKind kind = switch (kindValue) {
                case "device" -> TriggerKind.DEVICE;
                case "external" -> TriggerKind.EXTERNAL;
                case "initialization" -> TriggerKind.INITIALIZATION;
                default -> throw new IllegalArgumentException("冻结计划触发器类型无法识别: " + kindValue);
            };
            String flowKey = requiredString(node.get(FIELD_FLOW_KEY), "entry.flowKey");
            String name = optionalString(node.get(FIELD_TRIGGER_NAME), "entry.name");
            String ui = optionalString(node.get(FIELD_TRIGGER_UI), "entry.ui");
            String interaction = optionalString(node.get(FIELD_INTERACTION), "entry.interaction");
            Map<String, Object> rawValues = requiredMap(node.get(FIELD_VALUES), "entry.values");
            Map<String, ValueType> values = new LinkedHashMap<>();
            rawValues.forEach((key, rawType) -> {
                String typeName = requiredString(rawType, "entry.values." + key);
                ValueType type = ValueType.fromId(typeName);
                if (type == null) {
                    throw new IllegalArgumentException("冻结计划值类型无法识别: " + key + "=" + typeName);
                }
                values.put(key, type);
            });
            Map<String, String> descriptions = new LinkedHashMap<>();
            Object rawDescriptions = node.get(FIELD_VALUE_DESCRIPTIONS);
            if (rawDescriptions instanceof Map<?, ?> map) map.forEach((key, value) -> {
                if (key instanceof String valueName && value instanceof String description) descriptions.put(valueName, description);
            });
            if (kind == TriggerKind.DEVICE && (isBlank(ui) || isBlank(interaction) || !values.isEmpty())) {
                throw new IllegalArgumentException("设备触发器必须有 ui/interaction 且不能声明外部值: " + flowKey);
            }
            if (kind == TriggerKind.EXTERNAL && isBlank(name)) {
                throw new IllegalArgumentException("外部触发器缺少 name: " + flowKey);
            }
            if (kind == TriggerKind.EXTERNAL && !externalNames.add(name)) {
                throw new IllegalArgumentException("冻结计划包含重复外部触发器名称: " + name);
            }
            if (kind == TriggerKind.DEVICE && !deviceRoutes.add(com.zwbd.agentnexus.sdui.orchestration.model.MenuInteraction.isMenu(interaction)
                    ? ui + "#" + interaction : interaction)) {
                throw new IllegalArgumentException("冻结计划包含重复设备触发器: " + ui + "#" + interaction);
            }
            entries.add(new TriggerEntry(kind, flowKey, name, ui, interaction, values, descriptions));
        }
        // 初始化入口由冻结触发器目录确定，不能因冗余字段省略而使整批部署记录不可读。
        List<String> initialFlows = entries.stream().filter(TriggerEntry::isInitialization)
                .map(TriggerEntry::flowKey).toList();
        if (initialFlows.size() > 1) {
            throw new IllegalArgumentException("冻结计划包含重复初始化入口");
        }
        String initializationFlowKey = initialFlows.isEmpty() ? null : initialFlows.get(0);
        if (plan.containsKey(FIELD_INITIAL_FLOW) && !java.util.Objects.equals(initializationFlowKey,
                optionalString(plan.get(FIELD_INITIAL_FLOW), FIELD_INITIAL_FLOW))) {
            throw new IllegalArgumentException("冻结初始化触发器不一致");
        }
        return TriggerCatalog.ofFrozen(businessId, entries, initializationFlowKey);
    }

    /**
     * 编成一台设备的编译产物片段。
     *
     * <p>{@code uis} 是界面资源（{@code template} + 静态字段）的冻结快照。运行时（M6）渲染
     * {@code ui.show} 需要它——按 D3 运行时只读冻结计划，不回读当前定义，因此界面资源必须跟着
     * 冻结一起固化，否则设备按旧配置在跑时，界面定义已被编辑器改掉。</p>
     */
    public static Map<String, Object> toMap(TriggerCatalog triggerCatalog,
                                            List<SceneDraft> sceneDrafts, List<PlanStep> platformSteps,
                                            List<UiResource> uis) {
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put(FIELD_PLAN_VERSION, PLAN_VERSION);
        List<Map<String, Object>> entries = new ArrayList<>();
        if (triggerCatalog != null) {
            for (TriggerEntry entry : triggerCatalog.entries()) {
                entries.add(triggerEntryToMap(entry));
            }
        }
        plan.put(FIELD_ENTRIES, entries);
        plan.put(FIELD_INITIAL_FLOW, triggerCatalog == null ? null : triggerCatalog.initializationFlowKey());
        List<Map<String, Object>> scenes = new ArrayList<>();
        if (sceneDrafts != null) {
            sceneDrafts.forEach(scene -> scenes.add(sceneToMap(scene)));
        }
        plan.put(FIELD_SCENES, scenes);
        List<Map<String, Object>> steps = new ArrayList<>();
        if (platformSteps != null) {
            platformSteps.forEach(step -> steps.add(stepToMap(step)));
        }
        plan.put(FIELD_PLATFORM_STEPS, steps);
        if (uis != null) {
            List<Map<String, Object>> uiNodes = new ArrayList<>();
            uis.forEach(resource -> uiNodes.add(uiToMap(resource)));
            plan.put(FIELD_UIS, uiNodes);
        }
        return plan;
    }

    private static Map<String, Object> triggerEntryToMap(TriggerEntry entry) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put(FIELD_KIND, entry.kind().id());
        node.put(FIELD_FLOW_KEY, entry.flowKey());
        node.put(FIELD_TRIGGER_NAME, entry.name());
        node.put(FIELD_TRIGGER_UI, entry.ui());
        node.put(FIELD_INTERACTION, entry.interaction());
        Map<String, Object> values = new LinkedHashMap<>();
        entry.values().forEach((name, type) -> values.put(name, type == null ? null : type.id()));
        node.put(FIELD_VALUES, values);
        if (!entry.valueDescriptions().isEmpty()) node.put(FIELD_VALUE_DESCRIPTIONS, entry.valueDescriptions());
        return node;
    }

    private static Map<String, Object> uiToMap(UiResource resource) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put(FIELD_UI_KEY, resource.key());
        node.put(FIELD_UI_OWNER, resource.owner().id());
        node.put(FIELD_UI_TEMPLATE, resource.template());
        node.put(FIELD_UI_FIELDS, resource.fields() == null ? Map.of() : resource.fields());
        return node;
    }

    private static Map<String, Object> sceneToMap(SceneDraft scene) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put(FIELD_ID, scene.id());
        node.put(FIELD_NAME, scene.name());
        List<Map<String, Object>> bindings = new ArrayList<>();
        for (SceneDraft.Binding binding : scene.bindings()) {
            Map<String, Object> bindingNode = new LinkedHashMap<>();
            bindingNode.put(FIELD_TRIGGER_KIND, binding.kind().name().toLowerCase());
            bindingNode.put(FIELD_TRIGGER, binding.name());
            List<Map<String, Object>> responses = new ArrayList<>();
            for (SceneDraft.Response step : binding.responses()) {
                Map<String, Object> stepNode = new LinkedHashMap<>();
                stepNode.put(FIELD_ACTION, step.action());
                if (step.resource() != null) stepNode.put("resource", step.resource().raw());
                if (!step.params().isEmpty()) {
                    stepNode.put(FIELD_PARAMS, step.params());
                }
                responses.add(stepNode);
            }
            bindingNode.put(FIELD_RESPONSES, responses);
            bindingNode.put("report_after", binding.reportAfter());
            bindings.add(bindingNode);
        }
        node.put(FIELD_BINDINGS, bindings);
        return node;
    }

    private static Map<String, Object> stepToMap(PlanStep step) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put(FIELD_KIND, step.kind().name().toLowerCase());
        node.put(FIELD_FLOW_KEY, step.flowKey());
        node.put(FIELD_STEP_INDEX, step.stepIndex());
        // PLATFORM / REJECT 形态下 PlanStep.action() 为 null（它只存"下沉的终端动作名"），
        // 这里回落原始步骤动作名，否则反序列化重建 FlowStep 时会因 action 为空抛异常。
        node.put(FIELD_ACTION, step.action() != null ? step.action()
                : (step.step() == null ? null : step.step().action()));
        if (!step.params().isEmpty()) {
            node.put(FIELD_PARAMS, step.params());
        }
        node.put(FIELD_REASON, step.reason());
        FlowStep source = step.step();
        if (source != null) {
            if (source.target() != null) {
                node.put(FIELD_TARGET, source.target().id());
            }
            // 平台步骤的完整参数必须固化：运行时（M6）要靠 with / produces / ui / bind 还原
            // "这一步到底要拿什么输入、产出什么、显示哪个界面"。若只存 action 名，运行时只能
            // 靠猜，而猜错比明确失败更糟。
            if (!source.with().isEmpty()) {
                Map<String, Object> with = new LinkedHashMap<>();
                source.with().forEach((name, argument) -> with.put(name, argument.raw()));
                node.put(FIELD_WITH, with);
            }
            if (!source.produces().isEmpty()) {
                Map<String, Object> produces = new LinkedHashMap<>();
                source.produces().forEach((slot, ref) -> produces.put(slot, ref.wire()));
                node.put(FIELD_PRODUCES, produces);
            }
            if (source.ui() != null) {
                node.put(FIELD_UI, source.ui());
            }
            if (!source.bind().isEmpty()) {
                Map<String, Object> bind = new LinkedHashMap<>();
                source.bind().forEach((field, ref) -> bind.put(field, ref.raw()));
                node.put(FIELD_BIND, bind);
            }
        }
        return node;
    }

    /**
     * 从固化片段还原平台步骤。
     *
     * <p>这里只还原平台步骤，因为它们是运行时（M6）续接的依据；场景草稿仅由协议适配器消费。</p>
     */
    private static List<PlanStep> platformStepsOf(Map<String, Object> plan) {
        requireSupported(plan);
        List<PlanStep> steps = new ArrayList<>();
        List<?> list = requiredList(plan.get(FIELD_PLATFORM_STEPS), FIELD_PLATFORM_STEPS);
        for (Object item : list) {
            steps.add(stepFromMap(requiredMap(item, FIELD_PLATFORM_STEPS + "[]")));
        }
        return List.copyOf(steps);
    }

    /**
     * 从固化片段还原界面资源（{@code ui.show} 渲染用）。
     *
     * <p>返回 {@code key → UiResource}。可读取的计划版本必须包含 {@code uis} 数组（可以为空数组），
     * 缺失或畸形表示冻结数据损坏，明确失败而不是静默当成无界面。</p>
     */
    private static List<UiResource> uiListOf(Map<String, Object> plan) {
        requireSupported(plan);
        List<UiResource> result = new ArrayList<>();
        for (Object item : requiredList(plan.get(FIELD_UIS), FIELD_UIS)) {
            Map<String, Object> node = requiredMap(item, FIELD_UIS + "[]");
            String key = requiredString(node.get(FIELD_UI_KEY), "ui.key");
            DeviceRole role = roleOf(node.get(FIELD_UI_OWNER), "ui.owner");
            String template = requiredString(node.get(FIELD_UI_TEMPLATE), "ui.template");
            Map<String, Object> fields = requiredMap(node.get(FIELD_UI_FIELDS), "ui.fields");
            if (result.stream().anyMatch(ui -> ui.key().equals(key))) {
                throw new IllegalArgumentException("冻结计划包含重复界面 key: " + key);
            }
            result.add(new UiResource(key, role, template, fields));
        }
        return List.copyOf(result);
    }

    private static PlanStep stepFromMap(Map<String, Object> node) {
        String flowKey = requiredString(node.get(FIELD_FLOW_KEY), "platformStep.flowKey");
        Object rawStepIndex = node.get(FIELD_STEP_INDEX);
        if (!(rawStepIndex instanceof Number number) || number.intValue() < 0
                || number.doubleValue() != number.intValue()) {
            throw new IllegalArgumentException("冻结计划 platformStep.stepIndex 必须是非负整数");
        }
        int stepIndex = number.intValue();
        String kind = requiredString(node.get(FIELD_KIND), "platformStep.kind");
        String action = requiredString(node.get(FIELD_ACTION), "platformStep.action");
        Object rawParams = node.get(FIELD_PARAMS);
        Map<String, Object> params = rawParams == null ? Map.of()
                : requiredMap(rawParams, "platformStep.params");
        String reason = optionalString(node.get(FIELD_REASON), "platformStep.reason");
        DeviceRole role = node.containsKey(FIELD_TARGET) ? roleOf(node.get(FIELD_TARGET), "platformStep.target") : null;

        // 还原平台步骤时把原始参数一并重建（M6 运行时取值 / 产出 / 显示界面的依据）。
        // 下沉步骤不会出现在 platformSteps 里，这里按平台步骤的形态还原即可。
        Map<String, ValueArgument> with = new LinkedHashMap<>();
        Map<String, Object> rawWith = optionalMap(node, FIELD_WITH, "platformStep.with");
        if (rawWith != null) {
            rawWith.forEach((name, raw) -> with.put(name, ValueArgument.of(raw)));
        }
        Map<String, ValueReference> produces = new LinkedHashMap<>();
        Map<String, Object> rawProduces = optionalMap(node, FIELD_PRODUCES, "platformStep.produces");
        if (rawProduces != null) {
            rawProduces.forEach((slot, raw) -> {
                ValueReference ref = ValueReference.parse(string(raw));
                if (ref == null) {
                    throw new IllegalArgumentException("冻结计划产出引用无效: " + slot + "=" + raw);
                }
                produces.put(slot, ref);
            });
        }
        String ui = optionalString(node.get(FIELD_UI), "platformStep.ui");
        Map<String, ValueArgument> bind = new LinkedHashMap<>();
        Map<String, Object> rawBind = optionalMap(node, FIELD_BIND, "platformStep.bind");
        if (rawBind != null) {
            rawBind.forEach((field, raw) -> bind.put(field, ValueArgument.of(raw)));
        }

        FlowStep step = new FlowStep(role, action, with, produces, ui, bind);

        return switch (kind) {
            case "platform" -> PlanStep.platform(step, flowKey, stepIndex, reason == null ? "" : reason);
            case "reject" -> PlanStep.reject(step, flowKey, stepIndex, reason == null ? "" : reason);
            case "sink" -> PlanStep.sink(step, flowKey, stepIndex, action, params);
            default -> throw new IllegalArgumentException("冻结计划步骤类型无法识别: " + kind);
        };
    }

    private static String string(Object raw) {
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).trim();
        return text.isEmpty() ? null : text;
    }

    private static String requiredString(Object raw, String field) {
        if (!(raw instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException("冻结计划字段 " + field + " 缺失或不是非空字符串");
        }
        return text.trim();
    }

    private static String optionalString(Object raw, String field) {
        if (raw == null) {
            return null;
        }
        if (!(raw instanceof String text)) {
            throw new IllegalArgumentException("冻结计划字段 " + field + " 不是字符串");
        }
        return text.trim();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static Map<String, Object> requiredMap(Object raw, String field) {
        if (!(raw instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("冻结计划字段 " + field + " 必须是对象");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new IllegalArgumentException("冻结计划字段 " + field + " 含非字符串键");
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    private static List<?> requiredList(Object raw, String field) {
        if (!(raw instanceof List<?> list)) {
            throw new IllegalArgumentException("冻结计划字段 " + field + " 必须是数组");
        }
        return list;
    }

    private static Map<String, Object> optionalMap(Map<String, Object> node, String key, String field) {
        Object raw = node.get(key);
        return raw == null ? null : requiredMap(raw, field);
    }

    private static DeviceRole roleOf(Object raw, String field) {
        String role = requiredString(raw, field);
        return switch (role) {
            case "local" -> DeviceRole.LOCAL;
            case "target" -> DeviceRole.TARGET;
            default -> throw new IllegalArgumentException("冻结计划角色无法识别: " + field + "=" + role);
        };
    }

    private static void requireSupported(Map<String, Object> plan) {
        if (!supports(plan)) {
            Object version = plan == null ? null : plan.get(FIELD_PLAN_VERSION);
            throw new IllegalArgumentException("不支持的冻结计划版本: " + version);
        }
    }

}
