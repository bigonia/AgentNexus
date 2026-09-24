package com.zwbd.agentnexus.sdui.orchestration.compile;

import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import com.zwbd.agentnexus.sdui.v2.business.BusinessScene;
import com.zwbd.agentnexus.sdui.v2.business.ResponseStep;
import com.zwbd.agentnexus.sdui.v2.business.TriggerBinding;
import com.zwbd.agentnexus.sdui.v2.business.TriggerSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 编译产物的编解码：把一台设备的 scenes 草稿 + 平台步骤固化成 JSON，再能读回来。
 *
 * <h2>为什么是 JSON 而不是模型对象</h2>
 * <p>同 {@code TriggerPlanCodec}：部署记录要跨版本存活，JSON 只认字段名，字段名由契约规定，
 * 类结构重构不破坏旧记录。冻结计划里"触发器那半张表"已有 {@code TriggerPlanCodec}，
 * 本类补上"编译那半张表"——scenes 草稿与留在平台的步骤。</p>
 *
 * <h2>草稿 vs 下发配置</h2>
 * <p>这里固化的是<b>草稿</b>（token 未注入、{@code configVersion=0}）。下发时的 token 注入
 * （{@code BusinessConfigService.prepare}）归 M8 部署，下发成功后由部署服务把含 token 的配置
 * 固化到逐台部署结果。本类只回答"这台设备该收到什么规则、平台该接着做什么"——那是编译的结论，
 * 与"这次真的发出去了什么"（下发）是两层事实。</p>
 *
 * <h2>形状</h2>
 * <pre>
 * { "scenes": [ {"id":"sc-...", "name":"record.start",
 *                "bindings":[ {"trigger":"button.pwr.short_press", "source":"physical",
 *                              "responses":[{"name":"audio.record.start"}]} ]} ],
 *   "platformSteps": [ {"kind":"platform","flowKey":"record.done","stepIndex":1,
 *                       "action":"ai.stt","params":{...},"reason":"..."} ] }
 * </pre>
 */
public final class ScenePlanCodec {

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
    private static final String FIELD_SOURCE = "source";
    private static final String FIELD_RESPONSES = "responses";
    private static final String FIELD_ACTION = "action";
    private static final String FIELD_PARAMS = "params";
    private static final String FIELD_KIND = "kind";
    private static final String FIELD_FLOW_KEY = "flowKey";
    private static final String FIELD_STEP_INDEX = "stepIndex";
    private static final String FIELD_REASON = "reason";
    private static final String FIELD_TARGET = "target";
    private static final String FIELD_WITH = "with";
    private static final String FIELD_PRODUCES = "produces";
    private static final String FIELD_UI = "ui";
    private static final String FIELD_BIND = "bind";

    private ScenePlanCodec() {
    }

    /**
     * 编成一台设备的编译产物片段。
     *
     * <p>{@code uis} 是界面资源（{@code template} + 静态字段）的冻结快照。运行时（M6）渲染
     * {@code ui.show} 需要它——按 D3 运行时只读冻结计划，不回读当前定义，因此界面资源必须跟着
     * 冻结一起固化，否则设备按旧配置在跑时，界面定义已被编辑器改掉。</p>
     */
    public static Map<String, Object> toMap(SceneCompiler.Result result, List<UiResource> uis) {
        Map<String, Object> plan = new LinkedHashMap<>();
        List<Map<String, Object>> scenes = new ArrayList<>();
        result.config().scenes().forEach(scene -> scenes.add(sceneToMap(scene)));
        plan.put(FIELD_SCENES, scenes);
        List<Map<String, Object>> steps = new ArrayList<>();
        result.platformSteps().forEach(step -> steps.add(stepToMap(step)));
        plan.put(FIELD_PLATFORM_STEPS, steps);
        if (uis != null) {
            List<Map<String, Object>> uiNodes = new ArrayList<>();
            uis.forEach(resource -> uiNodes.add(uiToMap(resource)));
            plan.put(FIELD_UIS, uiNodes);
        }
        return plan;
    }

    private static Map<String, Object> uiToMap(UiResource resource) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put(FIELD_UI_KEY, resource.key());
        node.put(FIELD_UI_OWNER, resource.owner().id());
        node.put(FIELD_UI_TEMPLATE, resource.template());
        node.put(FIELD_UI_FIELDS, resource.fields() == null ? Map.of() : resource.fields());
        return node;
    }

    private static Map<String, Object> sceneToMap(
            com.zwbd.agentnexus.sdui.v2.business.BusinessScene scene) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put(FIELD_ID, scene.id());
        node.put(FIELD_NAME, scene.name());
        List<Map<String, Object>> bindings = new ArrayList<>();
        for (com.zwbd.agentnexus.sdui.v2.business.TriggerBinding binding : scene.bindings()) {
            Map<String, Object> bindingNode = new LinkedHashMap<>();
            bindingNode.put(FIELD_TRIGGER, binding.wireTrigger());
            bindingNode.put(FIELD_SOURCE,
                    binding.source() == null ? null : binding.source().wire());
            List<Map<String, Object>> responses = new ArrayList<>();
            for (com.zwbd.agentnexus.sdui.v2.business.ResponseStep step : binding.responses()) {
                Map<String, Object> stepNode = new LinkedHashMap<>();
                stepNode.put(FIELD_NAME, step.action());
                if (!step.params().isEmpty()) {
                    stepNode.put(FIELD_PARAMS, step.params());
                }
                responses.add(stepNode);
            }
            bindingNode.put(FIELD_RESPONSES, responses);
            bindings.add(bindingNode);
        }
        node.put(FIELD_BINDINGS, bindings);
        return node;
    }

    private static Map<String, Object> stepToMap(CompileStep step) {
        Map<String, Object> node = new LinkedHashMap<>();
        node.put(FIELD_KIND, step.kind().name().toLowerCase());
        node.put(FIELD_FLOW_KEY, step.flowKey());
        node.put(FIELD_STEP_INDEX, step.stepIndex());
        // PLATFORM / REJECT 形态下 CompileStep.action() 为 null（它只存"下沉的终端动作名"），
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
                source.bind().forEach((field, ref) -> bind.put(field, ref.wire()));
                node.put(FIELD_BIND, bind);
            }
        }
        return node;
    }

    /**
     * 从固化片段还原平台步骤。
     *
     * <p>scenes 草稿的反向还原（{@code BusinessScene.fromPersisted}）在
     * {@code BusinessConfig.fromPersisted} 里已有，本类不重复；这里只还原本类新增的
     * {@code platformSteps}，因为它们是运行时（M6）续接的依据。</p>
     */
    public static List<CompileStep> platformStepsOf(Map<String, Object> plan) {
        if (plan == null) {
            return List.of();
        }
        List<CompileStep> steps = new ArrayList<>();
        Object raw = plan.get(FIELD_PLATFORM_STEPS);
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        for (Object item : list) {
            Map<String, Object> node = asMap(item);
            if (node == null) {
                continue;
            }
            CompileStep step = stepFromMap(node);
            if (step != null) {
                steps.add(step);
            }
        }
        return steps;
    }

    /**
     * 从固化片段还原界面资源（{@code ui.show} 渲染用）。
     *
     * <p>返回 {@code key → UiResource}。冻结计划没带 {@code uis} 时返回空表——
     * 那通常意味着这份冻结计划早于"界面资源固化"这一版，运行时按缺资源如实失败，
     * 而不是回读当前定义（D3）。</p>
     */
    public static Map<String, UiResource> uisOf(Map<String, Object> plan) {
        if (plan == null) {
            return Map.of();
        }
        Map<String, UiResource> result = new LinkedHashMap<>();
        Object raw = plan.get(FIELD_UIS);
        if (!(raw instanceof List<?> list)) {
            return Map.of();
        }
        for (Object item : list) {
            Map<String, Object> node = asMap(item);
            if (node == null) {
                continue;
            }
            String key = string(node.get(FIELD_UI_KEY));
            if (key == null) {
                continue;
            }
            String owner = string(node.get(FIELD_UI_OWNER));
            String template = string(node.get(FIELD_UI_TEMPLATE));
            Map<String, Object> fields = asMap(node.get(FIELD_UI_FIELDS));
            DeviceRole role = owner == null ? DeviceRole.LOCAL : DeviceRole.fromId(owner);
            result.put(key, new UiResource(key, role, template,
                    fields == null ? Map.of() : fields));
        }
        return result;
    }

    /**
     * 从固化片段还原**这台设备该收到的规则组草稿**（token 未注入、{@code configVersion=0}）。
     *
     * <p>这是 M8 部署下发与"上线后手动重试"的共同输入：{@code DeploymentFreezeService} 冻结时把
     * 编译产物固化成了 JSON，而真正下发（{@code business.scenes.replace}）需要先把草稿还原成
     * {@link BusinessConfig}，再交给 {@code BusinessConfigService.prepare} 注入 token 与版本号。
     * 还原**不签发任何 token**——草稿阶段云端 Trigger 与上报 Response 的 token 都还是空的，
     * 注入是下发的职责，不是还原的职责。</p>
     *
     * <p>字段名与 {@link #sceneToMap} 严格对仗：{@code trigger} 存的是 wire 名字（{@code
     * binding.wireTrigger()}），还原时用 {@link TriggerSource#infer} 从名字推断来源、用
     * {@link TriggerSource#tokenOf} 从名字里取 token——与 {@code TriggerBinding.fromPersisted} 走
     * 同一份前缀常量，不在这里另写一套。</p>
     */
    public static BusinessConfig scenesOf(Map<String, Object> plan) {
        if (plan == null) {
            return BusinessConfig.empty(null, 0L);
        }
        List<BusinessScene> scenes = new ArrayList<>();
        Object raw = plan.get(FIELD_SCENES);
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> node = asMap(item);
                if (node == null) {
                    continue;
                }
                BusinessScene scene = sceneFromMap(node);
                if (scene != null) {
                    scenes.add(scene);
                }
            }
        }
        return new BusinessConfig(null, 0L, scenes);
    }

    private static BusinessScene sceneFromMap(Map<String, Object> node) {
        String id = string(node.get(FIELD_ID));
        if (id == null) {
            return null;
        }
        String name = string(node.get(FIELD_NAME));
        List<TriggerBinding> bindings = new ArrayList<>();
        Object rawBindings = node.get(FIELD_BINDINGS);
        if (rawBindings instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> bindingNode = asMap(item);
                if (bindingNode == null) {
                    continue;
                }
                TriggerBinding binding = bindingFromMap(bindingNode);
                if (binding != null) {
                    bindings.add(binding);
                }
            }
        }
        return new BusinessScene(id, name, bindings);
    }

    private static TriggerBinding bindingFromMap(Map<String, Object> node) {
        String wire = string(node.get(FIELD_TRIGGER));
        if (wire == null) {
            return null;
        }
        TriggerSource source = null;
        Object rawSource = node.get(FIELD_SOURCE);
        if (rawSource instanceof String text) {
            source = TriggerSource.fromWire(text);
        }
        if (source == null) {
            source = TriggerSource.infer(wire);
        }
        String token = TriggerSource.tokenOf(wire);
        List<ResponseStep> responses = new ArrayList<>();
        Object rawResponses = node.get(FIELD_RESPONSES);
        if (rawResponses instanceof List<?> list) {
            for (Object item : list) {
                Map<String, Object> stepNode = asMap(item);
                if (stepNode == null) {
                    continue;
                }
                String action = string(stepNode.get(FIELD_NAME));
                if (action == null) {
                    continue;
                }
                Map<String, Object> params = asMap(stepNode.get(FIELD_PARAMS));
                responses.add(new ResponseStep(action, params == null ? Map.of() : params));
            }
        }
        // 冻结计划里没有存 contextRef（它只存 wire 名字 + source + responses），
        // 还原出的绑定 contextRef 为空——下发时 BusinessConfigService.prepareBinding 会按
        // binding.hasContext() 判空，退化为 "binding:<sceneId>/<triggerId>"。这对下发无碍：
        // contextRef 真正的恢复依据是 report token 里的 deploymentId + flowKey（D3），
        // 那是在 prepare 阶段按环节填的，不依赖这里还原的 contextRef。
        return new TriggerBinding(wire, source, token, responses, null);
    }

    /**
     * 从固化片段取该设备角色的**初始界面**（{@code uis[]} 里第一个归属该角色的界面）。
     *
     * <p>M8 部署下发的"装上 = 显示第一个界面"要用它。初始界面是"配置里第一个"，由 {@code uis[]}
     * 顺序表达（业务模型 §4），而 {@link #uisOf} 还原成 Map 会丢掉这个顺序，所以这里直接遍历
     * 原始列表、取第一个 {@code owner} 匹配的界面。角色不匹配（本机设备配了个对端界面打头）时
     * 跳过——镜像编译后对端设备的初始界面 owner 已被换成 {@code target}。</p>
     */
    public static Optional<UiResource> initialUiOf(Map<String, Object> plan, DeviceRole role) {
        if (plan == null || role == null) {
            return Optional.empty();
        }
        Object raw = plan.get(FIELD_UIS);
        if (!(raw instanceof List<?> list)) {
            return Optional.empty();
        }
        for (Object item : list) {
            Map<String, Object> node = asMap(item);
            if (node == null) {
                continue;
            }
            String key = string(node.get(FIELD_UI_KEY));
            if (key == null) {
                continue;
            }
            String owner = string(node.get(FIELD_UI_OWNER));
            DeviceRole uiRole = owner == null ? DeviceRole.LOCAL : DeviceRole.fromId(owner);
            if (uiRole == role) {
                String template = string(node.get(FIELD_UI_TEMPLATE));
                Map<String, Object> fields = asMap(node.get(FIELD_UI_FIELDS));
                return Optional.of(new UiResource(key, uiRole, template,
                        fields == null ? Map.of() : fields));
            }
        }
        return Optional.empty();
    }

    private static CompileStep stepFromMap(Map<String, Object> node) {
        String flowKey = string(node.get(FIELD_FLOW_KEY));
        int stepIndex = node.get(FIELD_STEP_INDEX) instanceof Number number ? number.intValue() : -1;
        if (flowKey == null || stepIndex < 0) {
            return null;
        }
        String kind = string(node.get(FIELD_KIND));
        String action = string(node.get(FIELD_ACTION));
        Map<String, Object> params = asMap(node.get(FIELD_PARAMS));
        if (params == null) {
            params = Map.of();
        }
        String reason = string(node.get(FIELD_REASON));
        String target = string(node.get(FIELD_TARGET));
        DeviceRole role = target == null ? null : DeviceRole.fromId(target);

        // 动作名缺失（旧数据、或平台步骤只存了下沉动作名而没回落）时，这一条无法重建为
        // 可执行的 FlowStep，如实跳过而不是构造一个动作名为空的步骤（那会在运行时抛异常）。
        if (action == null || action.isBlank()) {
            return null;
        }

        // 还原平台步骤时把原始参数一并重建（M6 运行时取值 / 产出 / 显示界面的依据）。
        // 下沉步骤不会出现在 platformSteps 里，这里按平台步骤的形态还原即可。
        Map<String, ValueArgument> with = new LinkedHashMap<>();
        Map<String, Object> rawWith = asMap(node.get(FIELD_WITH));
        if (rawWith != null) {
            rawWith.forEach((name, raw) -> with.put(name, ValueArgument.of(raw)));
        }
        Map<String, ValueReference> produces = new LinkedHashMap<>();
        Map<String, Object> rawProduces = asMap(node.get(FIELD_PRODUCES));
        if (rawProduces != null) {
            rawProduces.forEach((slot, raw) -> {
                ValueReference ref = ValueReference.parse(string(raw));
                if (ref != null) {
                    produces.put(slot, ref);
                }
            });
        }
        String ui = string(node.get(FIELD_UI));
        Map<String, ValueReference> bind = new LinkedHashMap<>();
        Map<String, Object> rawBind = asMap(node.get(FIELD_BIND));
        if (rawBind != null) {
            rawBind.forEach((field, raw) -> {
                ValueReference ref = ValueReference.parse(string(raw));
                if (ref != null) {
                    bind.put(field, ref);
                }
            });
        }

        FlowStep step = new FlowStep(role, action, with, produces, ui, bind);

        return switch (kind == null ? "platform" : kind) {
            case "platform" -> CompileStep.platform(step, flowKey, stepIndex, reason == null ? "" : reason);
            case "reject" -> CompileStep.reject(step, flowKey, stepIndex, reason == null ? "" : reason);
            case "sink" -> CompileStep.sink(step, flowKey, stepIndex,
                    action == null ? "" : action, params);
            default -> null;
        };
    }

    private static String string(Object raw) {
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).trim();
        return text.isEmpty() ? null : text;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object raw) {
        return raw instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }
}
