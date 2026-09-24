package com.zwbd.agentnexus.sdui.orchestration.compile;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerEntry;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import com.zwbd.agentnexus.sdui.v2.business.BusinessScene;
import com.zwbd.agentnexus.sdui.v2.business.ResponseStep;
import com.zwbd.agentnexus.sdui.v2.business.TriggerBinding;
import com.zwbd.agentnexus.sdui.v2.business.TriggerSource;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把一份业务定义编译成<b>一台设备</b>的 {@code BusinessConfig}（scenes）+ 留在平台的步骤。
 *
 * <p>这是 M5 的核心：旧的 {@code WorkflowBusinessConfigAssembler} 面向节点图
 * （{@code NodeWorkflowDefinition}），本类面向环节模型（{@code BusinessDefinition}）。两者回答同一个
 * 问题——"这台设备该收到什么规则、平台该接着做什么"——但输入从"节点 + 边"换成了
 * "环节 + 一条有序步骤列表"。</p>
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
 *   <li><b>跨设备步骤</b>（{@code target} 是另一端）→ 留平台，但<b>不截断</b>本机前缀——它属于别的设备，
 *       不需要本设备提供输入，只是平台在收到交互上报后去协调；</li>
 *   <li><b>本机设备步骤</b>：
 *     <ul>
 *       <li>{@code ui.show} → 屏幕下发，运行时执行，截断；</li>
 *       <li>参数含 {@code @引用} → 依赖本次交互的值，截断；</li>
 *       <li>动作 {@code usableIn} 不含 {@code binding} → <b>显式拒绝</b>（R5，编译错误，不是"留平台"）；</li>
 *       <li>否则 → 下沉为 {@link ResponseStep}。</li>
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
 * <p>只要产生了任何平台步骤，就在本地响应序列尾部追加 {@code platform.interaction.report}
 * （token 由 {@code BusinessConfigService.prepare} 注入），让终端跑完本地序列后把链路交回平台。
 * 没有平台步骤时不追加，保持纯本地闭环。续接不限次数——平台收到上报后继续往下编译，再遇平台步骤
 * 就再截断、再补上报。</p>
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
    private final CapabilitySchemaV2 schema;

    private SceneCompiler(BusinessDefinition definition, TriggerCatalog catalog, DeviceRole role,
                          CapabilitySchemaV2 schema) {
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
                                 CapabilitySchemaV2 schema) {
        return new SceneCompiler(definition, catalog, role, schema).compile();
    }

    // ── 编译 ────────────────────────────────────────────────────────────────

    private Result compile() {
        List<ConfigProblem> problems = new ArrayList<>();
        List<BusinessScene> scenes = new ArrayList<>();
        List<CompileStep> platformSteps = new ArrayList<>();

        List<Flow> flows = definition.flows();
        for (int flowIndex = 0; flowIndex < flows.size(); flowIndex++) {
            Flow flow = flows.get(flowIndex);
            TriggerEntry trigger = triggerOf(flow);
            if (trigger == null) {
                // 没有触发器 = 首个环节（R21），它由平台在部署时激活，不产生 scene。
                // 它的步骤全部由平台执行（没有终端触发器在设备侧拉起本地响应序列），
                // 因此逐条编成 platformSteps，供 M6 在激活时按冻结计划线性执行。
                platformSteps.addAll(compileInitialFlow(flow));
                continue;
            }
            SceneOutcome outcome = compileFlow(flow, trigger);
            if (outcome.scene() != null) {
                scenes.add(outcome.scene());
            }
            platformSteps.addAll(outcome.platformSteps());
            problems.addAll(outcome.problems());
        }

        BusinessConfig config = new BusinessConfig(null, 0L, scenes);
        return new Result(config, platformSteps, problems);
    }

    /**
     * 编译首环节（无触发器）：全部步骤都是平台步骤。
     *
     * <p>首环节由平台部署时激活，设备侧没有触发器会拉起本地响应序列，因此不存在"下沉"——
     * 每一步都由平台在运行时执行。跨设备步骤（{@code target == target}）同样留平台
     * （平台去协调对端）；本机设备步骤也留平台（首环节没有交互点，无法绑定成终端本地响应）。</p>
     */
    private List<CompileStep> compileInitialFlow(Flow flow) {
        List<CompileStep> steps = new ArrayList<>();
        List<FlowStep> flowSteps = flow.steps();
        for (int stepIndex = 0; stepIndex < flowSteps.size(); stepIndex++) {
            FlowStep step = flowSteps.get(stepIndex);
            String reason;
            if (step.isCallback()) {
                reason = "平台隐含的续接点，之后的步骤由平台执行";
            } else if (step.target() != null) {
                reason = "首环节由平台激活，设备侧无触发器，本步骤（" + step.action()
                        + "）由平台在运行时执行";
            } else {
                reason = "平台步骤（" + step.action() + "），不进入终端本地响应序列";
            }
            steps.add(CompileStep.platform(step, flow.key(), stepIndex, reason));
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
    private record SceneOutcome(BusinessScene scene,
                                List<CompileStep> platformSteps,
                                List<ConfigProblem> problems) {
    }

    private SceneOutcome compileFlow(Flow flow, TriggerEntry trigger) {
        List<ConfigProblem> problems = new ArrayList<>();
        List<CompileStep> platformSteps = new ArrayList<>();
        List<ResponseStep> responses = new ArrayList<>();

        boolean platformPhase = false;

        List<FlowStep> steps = flow.steps();
        for (int stepIndex = 0; stepIndex < steps.size(); stepIndex++) {
            FlowStep step = steps.get(stepIndex);
            CompileStep compiled = compileStep(flow, stepIndex, step, platformPhase);
            switch (compiled.kind()) {
                case SINK -> responses.add(new ResponseStep(compiled.action(), compiled.params()));
                case PLATFORM -> {
                    platformSteps.add(compiled);
                    if (step.isPlatformStep()) {
                        // 只有平台步骤（target==null）才截断；跨设备步骤不截断本机前缀
                        platformPhase = true;
                    }
                }
                case REJECT -> {
                    problems.add(rejectProblem(flow, stepIndex, compiled.reason()));
                    platformPhase = true;
                }
            }
        }

        // 只要产生平台步骤，就在本地序列尾部补上报，让终端跑完本地部分后交回平台。
        // 注意：本地响应为空（所有步骤都留平台）也必须补——否则外部/设备触发器环节在终端侧
        // 只有一个空响应序列，触发后终端什么都不做、平台永远等不到上报，下发时还会被
        // "responses 不能为空"拒绝（M8 部署下发时暴露）。
        if (!platformSteps.isEmpty()) {
            responses.add(ResponseStep.of(V2Names.ACTION_PLATFORM_REPORT, Map.of()));
        }

        // 没有本地响应也没有平台步骤的环节：不产生 scene（空环节是 M4 的职责，这里如实不产出）。
        if (responses.isEmpty() && platformSteps.isEmpty()) {
            return new SceneOutcome(null, platformSteps, problems);
        }

        TriggerBinding binding = bindingOf(trigger, responses);
        if (binding == null) {
            return new SceneOutcome(null, platformSteps, problems);
        }
        BusinessScene scene = new BusinessScene(sceneIdOf(trigger.flowKey()), trigger.flowKey(), List.of(binding));
        return new SceneOutcome(scene, platformSteps, problems);
    }

    /**
     * 编译单个步骤。
     *
     * <p>{@code platformPhase} 表示"已经遇到平台步骤，之后的本机步骤都留平台"。
     * 跨设备步骤不设置 platformPhase——它不阻断本机前缀（M5 任务定义第 1 条）。</p>
     */
    private CompileStep compileStep(Flow flow, int stepIndex, FlowStep step, boolean platformPhase) {
        // 平台步骤（target == null）：ai.stt / ai.tts / platform.callback 等
        if (step.isPlatformStep()) {
            return CompileStep.platform(step, flow.key(), stepIndex,
                    step.isCallback() ? "平台隐含的续接点，之后的步骤由平台执行"
                            : "平台步骤（" + step.action() + "），不进入终端本地响应序列");
        }

        // 跨设备步骤：目标不是当前角色
        if (step.target() != role) {
            return CompileStep.platform(step, flow.key(), stepIndex,
                    "目标是对端（" + step.target().id() + "），由平台协调，不在本设备本地响应");
        }

        // 本机设备步骤
        if (platformPhase) {
            return CompileStep.platform(step, flow.key(), stepIndex,
                    "位于平台步骤之后，需平台在收到交互上报后再驱动");
        }

        if (step.isUiShow()) {
            return CompileStep.platform(step, flow.key(), stepIndex,
                    "显示界面（ui.show）由平台渲染并下发主视图，不在终端本地响应序列");
        }

        if (containsReference(step)) {
            return CompileStep.platform(step, flow.key(), stepIndex,
                    "参数包含 @引用，依赖本次交互的值，需平台在运行时求值");
        }

        return sinkOrReject(step, flow.key(), stepIndex);
    }

    private CompileStep sinkOrReject(FlowStep step, String flowKey, int stepIndex) {
        if (schema == null) {
            return CompileStep.reject(step, flowKey, stepIndex,
                    "设备能力 Schema 尚未同步，无法确认动作 " + step.action() + " 是否可用");
        }
        CapabilitySchemaV2.ActionSpec spec = schema.action(step.action());
        if (spec == null) {
            return CompileStep.reject(step, flowKey, stepIndex,
                    "终端能力 Schema 未声明动作 " + step.action());
        }
        if (!spec.usableInBinding()) {
            return CompileStep.reject(step, flowKey, stepIndex,
                    "动作 " + step.action() + " 未声明可用于本地响应序列（usableIn 不含 binding）");
        }
        return CompileStep.sink(step, flowKey, stepIndex, step.action(), literalParams(step));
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
        return step.with().values().stream().anyMatch(ValueArgument::isReference);
    }

    private ConfigProblem rejectProblem(Flow flow, int stepIndex, String reason) {
        return ConfigProblem.error(ConfigProblem.Codes.ACTION_NOT_SINKABLE,
                "flows[" + flow.key() + "].steps[" + stepIndex + "]",
                "一个可下沉到终端本地响应序列的动作", reason,
                "换成终端声明可用于本地绑定的动作，或把这一步交给平台执行");
    }

    /** 环节对应的触发器条目；首个环节（无 entry）返回 {@code null}。 */
    private TriggerEntry triggerOf(Flow flow) {
        FlowEntry entry = flow.entry();
        if (entry == null) {
            return null;
        }
        if (entry.isExternal()) {
            return catalog.external(entry.name()).orElse(null);
        }
        return catalog.device(entry.ui(), entry.interaction()).orElse(null);
    }

    /** 触发器 → 绑定。设备触发器用交互点，外部触发器用 platform.trigger（token 由 prepare 注入）。 */
    private TriggerBinding bindingOf(TriggerEntry trigger, List<ResponseStep> responses) {
        if (trigger.isExternal()) {
            return new TriggerBinding(V2Names.TRIGGER_PLATFORM_PREFIX, TriggerSource.PLATFORM, null,
                    responses, contextRefOf(trigger));
        }
        if (trigger.isDevice()) {
            return new TriggerBinding(trigger.interaction(), TriggerSource.PHYSICAL, null,
                    responses, contextRefOf(trigger));
        }
        return null;
    }

    /**
     * 上下文引用：交互上报回流后据此定位到"这个环节、这台设备"。
     *
     * <p>沿用旧模型的 {@code wf:<id>:<triggerNodeId>} 语义，换成环节模型后是
     * {@code biz:<businessId>:<flowKey>}——运行时（M6）按它恢复冻结计划。</p>
     */
    private String contextRefOf(TriggerEntry trigger) {
        return "biz:" + definition.id() + ":" + trigger.flowKey();
    }

    /**
     * scene id：由环节 key 派生。
     *
     * <p>三条要求同旧组装器：稳定（同一次部署的规则组与主视图用同一个 id）、短（终端限 1～31 bytes）、
     * 合法（可打印字符）。环节 key 是业务内唯一的字符串，直接取摘要前 12 位十六进制定长 15 字节
     * （"sc-"+12），碰撞概率在 ≤8 个 scene 的规模下可忽略。</p>
     */
    public static String sceneIdOf(String flowKey) {
        String source = flowKey == null ? "" : flowKey;
        String digest = HexFormat.of().formatHex(sha256(source)).substring(0, 12);
        return "sc-" + digest;
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    // ── 结果 ────────────────────────────────────────────────────────────────

    /**
     * 一台设备的编译结果。
     *
     * @param config        草稿配置（{@code configVersion=0}，token 未注入，由 prepare 完成）
     * @param platformSteps 留在平台的步骤，运行时（M6）据此续接
     * @param problems      编译期错误（显式拒绝等）
     */
    public record Result(BusinessConfig config,
                         List<CompileStep> platformSteps,
                         List<ConfigProblem> problems) {

        public boolean ok() {
            return problems.stream().noneMatch(ConfigProblem::isError);
        }

        public List<String> messages() {
            return problems.stream().map(ConfigProblem::toString).toList();
        }

        /** 本业务在这台设备上需要占用的 scene 数（含空 scene？不含——compileFlow 不产出空 scene）。 */
        public int sceneCount() {
            return config.scenes().size();
        }
    }
}
