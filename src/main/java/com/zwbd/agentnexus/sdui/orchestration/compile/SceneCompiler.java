package com.zwbd.agentnexus.sdui.orchestration.compile;

import com.zwbd.agentnexus.sdui.orchestration.model.MenuInteraction;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.plan.PlanStep;
import com.zwbd.agentnexus.sdui.orchestration.plan.SceneDraft;
import com.zwbd.agentnexus.sdui.orchestration.plan.SceneIdentity;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerEntry;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.orchestration.catalog.CapabilityPackaging;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 把一份业务定义编译成<b>一台设备</b>的协议无关场景草稿 + 留在平台的步骤。
 *
 * <p>这是 M5 的核心：本类把环节模型（{@code BusinessDefinition}）编译成
 * "这台设备该收到什么规则、平台该接着做什么"。</p>
 *
 * <h2>scene 怎么分（§15.7 硬约束 1）</h2>
 * <p><b>带规则的每个环节 = 一台设备上的一个 scene</b>。因此本类按环节产 scene，而不是按界面：
 * 环节的设备触发器挂在界面上，scene 随那个界面下发激活。整机上限 8 个，超额度由
 * {@link SceneQuotaService} 在编译后记账（本类只报"本业务需要几个 scene"）。</p>
 *
 * <h2>下沉判定（一条有序列表，遇平台步骤截断）</h2>
 * <p>遍历环节步骤，针对"当前设备角色"：</p>
 * <ul>
 *   <li><b>平台步骤</b>（{@code target == null}，如 {@code ai.stt} / {@code platform.callback}）→ 截断，
 *       其后全部留平台；</li>
 *   <li><b>跨设备步骤</b>（{@code target} 是另一端）→ 留平台并截断本机前缀，保持顺序；</li>
 *   <li><b>本机设备步骤</b>：
 *     <ul>
 *       <li>固定本机原生页面的 {@code ui.show} → 本地 page；动态页面留给平台；</li>
 *       <li>参数含 {@code @引用} → 依赖本次交互的值，截断；</li>
 *       <li>命令仅支持 {@code request} → 留平台执行；完全不在设备 Schema 中 → 编译错误；</li>
 *       <li>否则 → 下沉为编译器自有的响应草稿。</li>
 *     </ul>
 *   </li>
 * </ul>
 *
 * <h2>能力 Schema 从哪来</h2>
 * <p>下沉判定需要设备的能力 Schema（动作 {@code usableIn} 是最终依据）。它由调用方在编译时注入
 * （取该设备的能力快照，M7.6 已持久化）；为 {@code null} 表示能力尚未同步，本类返回编译错误而非
 * 猜测下沉——"部署成功 = 配置能被终端接受"，猜出来的下沉会在真机上被拒。</p>
 *
 * <h2>续接（M5.2）</h2>
 * <p>只要产生了任何平台步骤，就设置绑定 report_after 收尾上报属性
 * （协议适配器映射为终端绑定收尾字段），让终端跑完本地前缀后把链路交回平台；冻结计划中的剩余步骤由
 * M6 按原序继续执行，其中目标设备动作走平台请求通道。每个环节只需要这一次隐藏上报，不重复编译或
 * 再次注入触发器。没有平台步骤时不追加，保持纯本地闭环。</p>
 *
 * <h2>与 {@link TriggerCatalog} / {@code ScreenPlan} 的关系</h2>
 * <p>本类不重新解析触发器（那是 {@code TriggerCatalog} 的职责，已在冻结前编译好）也不重新推屏幕
 * （那是 {@code ScreenPlan} 的职责）。它只消费这两份已编译的产物，做"步骤 → 响应序列"的切分。
 * 屏幕下发（{@code ui.show} → {@code display.section.set}）不在本类发起——本类只把它标成平台步骤并
 * 留好定位，运行时（M6）据此执行。</p>
 */
public final class SceneCompiler {

    private final BusinessDefinition definition;
    private final TriggerCatalog catalog;
    private final DeviceRole role;
    private final DeviceCapabilities schema;

    private SceneCompiler(BusinessDefinition definition, TriggerCatalog catalog, DeviceRole role,
                          DeviceCapabilities schema) {
        this.definition = definition;
        this.catalog = catalog;
        this.role = role;
        this.schema = schema;
    }

    /**
     * 为某个设备角色编译。
     *
     * @param definition 业务定义（已通过 M4 校验）
     * @param catalog    已编译的触发器目录（已通过 M2 唯一性校验）
     * @param role       目标设备角色：本机或对端
     * @param schema     该设备的能力 Schema；{@code null} 表示尚未同步，动作可用性无法判定
     */
    public static Result compile(BusinessDefinition definition, TriggerCatalog catalog, DeviceRole role,
                                 DeviceCapabilities schema) {
        return new SceneCompiler(definition, catalog, role, schema).compile();
    }

    // ── 编译 ────────────────────────────────────────────────────────────────

    private Result compile() {
        List<ConfigProblem> problems = new ArrayList<>();
        List<SceneDraft> scenes = new ArrayList<>();
        List<PlanStep> platformSteps = new ArrayList<>();
        problems.addAll(checkUiCapabilities());
        problems.addAll(checkPackagedCapabilities());

        List<Flow> flows = definition.flows();
        for (int flowIndex = 0; flowIndex < flows.size(); flowIndex++) {
            Flow flow = flows.get(flowIndex);
            if (flow.entry() != null && flow.entry().isDevice()
                    && definition.ui(flow.entry().ui()).map(ui -> ui.owner() != role).orElse(false)) continue;
            TriggerEntry trigger = triggerOf(flow);
            if (trigger == null) continue;
            if (trigger.isInitialization()) {
                // 初始化触发器由平台事件激活，不产生终端 scene。
                // 它的步骤全部由平台执行（没有终端触发器在设备侧拉起本地响应序列），
                // 因此逐条编成 platformSteps，供 M6 在激活时按冻结计划线性执行。
                platformSteps.addAll(compileInitializationFlow(flow));
                continue;
            }
            SceneOutcome outcome = compileFlow(flow, trigger);
            if (outcome.scene() != null) {
                scenes.add(outcome.scene());
            }
            platformSteps.addAll(outcome.platformSteps());
            problems.addAll(outcome.problems());
        }

        return new Result(scenes, platformSteps, problems);
    }

    /** 冻结前以目标设备 Schema 校验真正会显示的模板，平台目录不能替代设备能力事实。 */
    private List<ConfigProblem> checkUiCapabilities() {
        Set<String> displayedUiKeys = new LinkedHashSet<>();
        definition.initialUi().ifPresent(ui -> displayedUiKeys.add(ui.key()));
        for (Flow flow : definition.flows()) {
            FlowEntry entry = flow.entry();
            if (entry != null && entry.isDevice() && entry.ui() != null) {
                displayedUiKeys.add(entry.ui());
            }
            for (FlowStep step : flow.steps()) {
                if (step.isUiShow() && step.ui() != null) {
                    displayedUiKeys.add(step.ui());
                }
            }
        }

        List<ConfigProblem> problems = new ArrayList<>();
        List<String> supported = schema == null || schema.surface() == null || schema.surface().ui() == null
                || schema.surface().ui().sectionTypes() == null
                ? List.of() : schema.surface().ui().sectionTypes();
        for (int index = 0; index < definition.uis().size(); index++) {
            UiResource ui = definition.uis().get(index);
            if (ui.owner() != role || !displayedUiKeys.contains(ui.key())) {
                continue;
            }
            String location = "uis[" + index + "].template";
            if (schema == null || schema.surface() == null || schema.surface().ui() == null) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.UI_CAPABILITY_UNAVAILABLE, location,
                        "已同步的目标设备 UI 能力 Schema", "缺失",
                        "先让目标设备完成能力同步，再冻结业务"));
            } else if (!supported.contains(ui.template())) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.UI_TEMPLATE_UNSUPPORTED, location,
                        "目标设备支持的 Section 类型之一（" + supported + "）", ui.template(),
                        "换成目标设备 Schema 声明支持的模板"));
            }
        }
        return problems;
    }

    private List<ConfigProblem> checkPackagedCapabilities() {
        List<ConfigProblem> problems = new ArrayList<>();
        Set<String> recipes = Set.of("audio.record", "audio.play", "ui.show", "image.show", "canvas.play", "light.sequence", "display.canvas");
        for (int flowIndex = 0; flowIndex < definition.flows().size(); flowIndex++) {
            List<FlowStep> steps = definition.flows().get(flowIndex).steps();
            for (int stepIndex = 0; stepIndex < steps.size(); stepIndex++) {
                FlowStep step = steps.get(stepIndex);
                if (step.target() == role && recipes.contains(step.action())
                        && !CapabilityPackaging.supports(schema, step)) {
                    problems.add(ConfigProblem.error(ConfigProblem.Codes.ACTION_NOT_SINKABLE,
                            "flows[" + flowIndex + "].steps[" + stepIndex + "].action",
                            "设备支持该包装能力所需的命令", step.action(),
                            "换用支持该能力的设备，或删除这一步"));
                }
                if (step.target() == role && Set.of("light.sequence", "display.canvas").contains(step.action())
                        && (!(step.with().get("creationId") instanceof com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Literal fixed)
                        || !(fixed.value() instanceof String))) {
                    problems.add(ConfigProblem.error(ConfigProblem.Codes.ACTION_PARAMETER_REQUIRED,
                            "flows[" + flowIndex + "].steps[" + stepIndex + "].with.creationId", "固定作品版本ID", "动态或缺失", "选择作品的creationId，不使用产物引用"));
                }
                String required = switch (step.action()) {
                    case "light.sequence", "display.canvas" -> "creationId";
                    case "image.show", "canvas.play" -> "image";
                    case "audio.play" -> step.with().containsKey("source") || step.with().containsKey("audio") || step.with().containsKey("text") || step.with().containsKey("tone")
                            ? null : "audio 或 text";
                    default -> null;
                };
                if (step.target() == role && required != null
                        && ("audio 或 text".equals(required) || !step.with().containsKey(required))) {
                    problems.add(ConfigProblem.error(ConfigProblem.Codes.ACTION_PARAMETER_REQUIRED,
                            "flows[" + flowIndex + "].steps[" + stepIndex + "].with",
                            required, "缺失", "填写能力所需的输入值或引用"));
                }
            }
        }
        return problems;
    }

    /**
     * 编译初始化环节（显式平台事件入口）：全部步骤都是平台步骤。
     *
     * <p>初始化环节由平台部署时激活，设备侧没有触发器会拉起本地响应序列，因此不存在"下沉"——
     * 每一步都由平台在运行时执行。跨设备步骤（{@code target == target}）同样留平台
     * （平台去协调对端）；本机设备步骤也留平台（初始化入口没有设备交互点，无法绑定成终端本地响应）。</p>
     */
    private List<PlanStep> compileInitializationFlow(Flow flow) {
        List<PlanStep> steps = new ArrayList<>();
        List<FlowStep> flowSteps = flow.steps();
        for (int stepIndex = 0; stepIndex < flowSteps.size(); stepIndex++) {
            FlowStep step = flowSteps.get(stepIndex);
            String reason;
            if (step.isCallback()) {
                reason = "平台隐含的续接点，之后的步骤由平台执行";
            } else if (step.target() != null) {
                reason = "初始化环节由平台激活，设备侧无交互点，本步骤（" + step.action()
                        + "）由平台在运行时执行";
            } else {
                reason = "平台步骤（" + step.action() + "），不进入终端本地响应序列";
            }
            steps.add(PlanStep.platform(step, flow.key(), stepIndex, reason));
        }
        return steps;
    }

    /**
     * 一个环节的编译结果。
     *
     * @param scene         产生的 scene；无本地响应且无平台步骤时可能为 {@code null}
     * @param platformSteps 留在平台的步骤（按顺序，含 reason）
     * @param problems      编译期错误（显式拒绝等）
     */
    private record SceneOutcome(SceneDraft scene,
                                List<PlanStep> platformSteps,
                                List<ConfigProblem> problems) {
    }

    private SceneOutcome compileFlow(Flow flow, TriggerEntry trigger) {
        List<ConfigProblem> problems = new ArrayList<>();
        List<PlanStep> platformSteps = new ArrayList<>();
        List<SceneDraft.Response> responses = new ArrayList<>();

        boolean platformPhase = false;

        List<FlowStep> steps = flow.steps();
        for (int stepIndex = 0; stepIndex < steps.size(); stepIndex++) {
            FlowStep step = steps.get(stepIndex);
            // 四个业务动作均可用；续接不占步。
            if (responses.size() >= 4) platformPhase = true;
            PlanStep compiled = compileStep(flow, stepIndex, step, platformPhase);
            switch (compiled.kind()) {
                case SINK -> responses.add(new SceneDraft.Response(compiled.action(), compiled.params(),
                        "resource.consume".equals(compiled.action()) ? step.with().values().stream()
                                .filter(value -> value instanceof ValueArgument.Catalog input && !input.metadata())
                                .map(value -> (ValueArgument.Catalog) value).findFirst().orElse(null) : null));
                case PLATFORM -> {
                    platformSteps.add(compiled);
                    platformPhase = true;
                }
                case REJECT -> {
                    problems.add(rejectProblem(flow, stepIndex, compiled.reason()));
                    platformPhase = true;
                }
            }
        }

        // 续接由绑定收尾上报，不占业务动作槽位。
        // 没有本地响应也没有平台步骤的环节：不产生 scene（空环节是 M4 的职责，这里如实不产出）。
        if (responses.isEmpty() && platformSteps.isEmpty()) {
            return new SceneOutcome(null, platformSteps, problems);
        }

        SceneDraft.TriggerKind triggerKind = trigger.isExternal()
                ? SceneDraft.TriggerKind.EXTERNAL : SceneDraft.TriggerKind.DEVICE;
        String triggerName = trigger.isExternal() ? trigger.name() : trigger.interaction();
        SceneDraft.Binding binding = new SceneDraft.Binding(triggerKind, triggerName, responses, !platformSteps.isEmpty());
        SceneDraft scene = new SceneDraft(SceneIdentity.idForFlow(catalog.businessId(), trigger.flowKey()), trigger.flowKey(),
                List.of(binding));
        return new SceneOutcome(scene, platformSteps, problems);
    }

    /**
     * 编译单个步骤。
     *
     * <p>{@code platformPhase} 表示"已经遇到平台步骤，之后的本机步骤都留平台"。
     * 跨设备步骤同样截断本地前缀，保持业务步骤顺序。</p>
     */
    private PlanStep compileStep(Flow flow, int stepIndex, FlowStep step, boolean platformPhase) {
        // 平台步骤（target == null）：ai.stt / ai.tts / platform.callback 等
        if (step.isPlatformStep()) {
            return PlanStep.platform(step, flow.key(), stepIndex,
                    step.isCallback() ? "平台隐含的续接点，之后的步骤由平台执行"
                            : "平台步骤（" + step.action() + "），不进入终端本地响应序列");
        }

        // 跨设备步骤：目标不是当前角色
        if (step.target() != role) {
            return PlanStep.platform(step, flow.key(), stepIndex,
                    "目标是对端（" + step.target().id() + "），由平台协调，不在本设备本地响应");
        }

        // 本机设备步骤
        if (platformPhase) {
            return PlanStep.platform(step, flow.key(), stepIndex,
                    "位于平台步骤之后，需平台在收到交互上报后再驱动");
        }

        if (step.isUiShow() && step.bind().isEmpty() && catalog.entries().stream()
                .anyMatch(entry -> entry.flowKey().equals(flow.key()) && entry.isDevice())) {
            var ui = definition.ui(step.ui()).orElse(null);
            if (ui != null && ui.owner() == role
                    && com.zwbd.agentnexus.sdui.v2.business.LocalPageLayout.preloadable(ui.template(), ui.fields())) {
                return PlanStep.sink(step, flow.key(), stepIndex, "display.page.show",
                        Map.of("page_id", SceneIdentity.pageId(catalog.businessId(), ui.key())));
            }
        }

        if (!containsReference(step)) {
            ValueArgument.Catalog resource = step.with().values().stream()
                    .filter(value -> value instanceof ValueArgument.Catalog input && !input.metadata())
                    .map(value -> (ValueArgument.Catalog) value).findFirst().orElse(null);
            if (Set.of("resource.consume", "audio.play", "image.show", "canvas.play", "light.sequence", "display.canvas").contains(step.action())
                    && resource != null && resource.frozen().get("sha256") instanceof String hash
                    && hash.matches("[0-9a-f]{64}") && schema != null
                    && schema.action("resource.consume") != null && schema.action("resource.consume").usableInBinding()) {
                Map<String, Object> params = new LinkedHashMap<>();
                params.put("sha256", hash);
                params.put("wait", true);
                for (String key : List.of("volume", "loop", "wait", "page_id")) {
                    if (step.with().get(key) instanceof ValueArgument.Literal value) params.put(key, value.value());
                }
                // 灯效的循环次数已编进资源内容，这里只表达"是否无限循环"。
                if ("light.sequence".equals(step.action())
                        && step.with().get("repeat") instanceof ValueArgument.Literal repeat
                        && repeat.value() instanceof Number number && number.intValue() == 0) {
                    params.put("loop", true);
                }
                return PlanStep.sink(step, flow.key(), stepIndex, "resource.consume", params);
            }
            // toggle 是本地按键开停；timed 必须保留平台定时与产物等待，home_demo 回放/转写依赖它。
            if ("audio.record".equals(step.action())
                    && definition.id().getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 63
                    && (!step.with().containsKey("mode")
                    || "toggle".equals(step.with().get("mode").raw()))) {
                Object operation = step.with().containsKey("operation") ? step.with().get("operation").raw() : "toggle";
                if (Set.of("start", "toggle", "stop").contains(operation)) {
                    String action = "audio.capture." + operation;
                    if (schema != null && schema.action(action) != null && schema.action(action).usableInBinding())
                        return PlanStep.sink(step, flow.key(), stepIndex, action, Map.of("context", definition.id()));
                }
            }
        }

        if (step.isUiShow() || java.util.Set.of("audio.play", "audio.record", "image.show", "canvas.play", "light.sequence", "display.canvas", "resource.consume")
                .contains(step.action())) {
            return PlanStep.platform(step, flow.key(), stepIndex,
                    "包装能力由平台执行，不进入终端本地响应序列");
        }

        if (containsReference(step)) {
            return PlanStep.platform(step, flow.key(), stepIndex,
                    "参数包含 @引用，依赖本次交互的值，需平台在运行时求值");
        }

        return sinkOrReject(step, flow.key(), stepIndex);
    }

    private PlanStep sinkOrReject(FlowStep step, String flowKey, int stepIndex) {
        if (schema == null) {
            return PlanStep.reject(step, flowKey, stepIndex,
                    "设备能力 Schema 尚未同步，无法确认动作 " + step.action() + " 是否可用");
        }
        DeviceCapabilities.Action spec = schema.action(step.action());
        if (spec == null) {
            return PlanStep.reject(step, flowKey, stepIndex,
                    "终端能力 Schema 未声明动作 " + step.action());
        }
        if (!spec.usableInBinding()) {
            if (spec.usableIn() != null && spec.usableIn().contains("request")) {
                return PlanStep.platform(step, flowKey, stepIndex,
                        "命令仅支持平台 Request，由平台在收到交互上报后执行");
            }
            return PlanStep.reject(step, flowKey, stepIndex,
                    "动作 " + step.action() + " 未声明平台 Request 或本地 Binding 入口");
        }
        return PlanStep.sink(step, flowKey, stepIndex, step.action(), literalParams(step));
    }

    /** 把步骤参数里的字面量展开为下发参数；引用已在上游判为平台步骤，这里只剩字面量。 */
    private Map<String, Object> literalParams(FlowStep step) {
        Map<String, Object> params = new LinkedHashMap<>();
        step.with().forEach((name, argument) -> {
            if (argument.isReference()) {
                // 理论到不了这里（引用已在 compileStep 判为平台步骤），但防御性跳过比静默错位诚实
                return;
            }
            params.put(name, argument.raw());
        });
        return params;
    }

    private boolean containsReference(FlowStep step) {
        return java.util.stream.Stream.concat(step.with().values().stream(), step.bind().values().stream())
                .anyMatch(ValueArgument::isReference);
    }

    private ConfigProblem rejectProblem(Flow flow, int stepIndex, String reason) {
        return ConfigProblem.error(ConfigProblem.Codes.ACTION_NOT_SINKABLE,
                "flows[" + flow.key() + "].steps[" + stepIndex + "]",
                "一个可下沉到终端本地响应序列的动作", reason,
                "选择目标终端已声明的命令");
    }

    /** 环节对应的显式触发器条目；未配置入口的草稿返回 null。 */
    private TriggerEntry triggerOf(Flow flow) {
        FlowEntry entry = flow.entry();
        if (entry == null) {
            return null;
        }
        if (entry.isInitialization()) return catalog.initialization().orElse(null);
        if (entry.isExternal()) {
            return catalog.external(entry.name()).orElse(null);
        }
        return catalog.device(entry.ui(), entry.interaction()).orElse(null);
    }

    // ── 结果 ────────────────────────────────────────────────────────────────

    /**
     * 一台设备的编译结果。
     *
     * @param scenes        协议无关场景草稿；协议适配器负责生成设备配置
     * @param platformSteps 留在平台的步骤，运行时（M6）据此续接
     * @param problems      编译期错误（显式拒绝等）
     */
    public record Result(List<SceneDraft> scenes,
                         List<PlanStep> platformSteps,
                         List<ConfigProblem> problems) {

        public Result {
            scenes = scenes == null ? List.of() : List.copyOf(scenes);
            platformSteps = platformSteps == null ? List.of() : List.copyOf(platformSteps);
            problems = problems == null ? List.of() : List.copyOf(problems);
        }

        public boolean ok() {
            return problems.stream().noneMatch(ConfigProblem::isError);
        }

        public List<String> messages() {
            return problems.stream().map(ConfigProblem::toString).toList();
        }

        /** 本业务在这台设备上需要占用的 scene 数（含空 scene？不含——compileFlow 不产出空 scene）。 */
        public int sceneCount() {
            return scenes.size();
        }

        public int bindingCount() {
            return scenes.stream().mapToInt(scene -> scene.bindings().size()).sum();
        }
    }

}
