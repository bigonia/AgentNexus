package com.zwbd.agentnexus.sdui.orchestration.validate;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigGate;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.orchestration.ui.ScreenPlan;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiCatalog;
import com.zwbd.agentnexus.sdui.section.SectionTypeCatalog;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 配置期校验器（M4）：下发前把五类错误全部在平台侧找出来。
 *
 * <h2>名字里的"配置期"是必须的</h2>
 * <p>平台里已有一个 {@code v2.business.BusinessConfigValidator}，它做的是**另一件事**：
 * 校验一次即将下发的 wire 报文（{@code business.scenes.replace} 的 body）合不合协议。
 * 本类校验的是**编排定义**（{@code BusinessDefinition}）立不立得住——阶段与判据都不同。
 * 两者同名会让 Spring 的默认 bean 名撞车（实测 `ConflictingBeanDefinitionException`），
 * 也会让"校验器只有一个"这条单一来源约束被读成"配置期与下发期是同一个东西"。
 * 因此本类叫 <b>Checker</b>：它是"编排定义能不能成立"的检查器，与 wire 校验器各管一段。</p>
 *
 * <h2>为什么必须有它，而不是"下发了看终端怎么说"</h2>
 * <p>终端的 {@code invalid_config} 与 {@code ui_rule_conflict} 都是**没有字段细节的单一错误码**：
 * 它们只能说"这份配置不行"，说不出"哪个环节的哪一步的哪个参数格"。全部配置一起被拒之后，
 * 用户手里的线索只有"部署失败"。所以校验必须发生在下发之前，且结果要能**定位**
 * （位置 + 期望 + 实际 + 怎么改，{@link ConfigProblem}）。</p>
 *
 * <h2>它汇的是几处的结论，而不是重新推一遍</h2>
 * <p>触发器目录（{@link TriggerCatalog}）、界面资源目录（{@link UiCatalog}）、屏幕声明
 * （{@link ScreenPlan}）各自只查自己看得见的东西——它们走过对应的引用，就不该有第二处再走一遍。
 * 本类做三件事：把它们的问题**汇总**成统一形状；补上三者都看不见的部分（值的名字空间、
 * 产出位置、类型契约、槽位与归属、scene 额度与菜单冲突）；给出可判定的事实（各槽位占几格 scene）。</p>
 *
 * <h2>什么不在这里</h2>
 * <ul>
 *   <li><b>环节内的分支 / 跳转 / 依赖 / 循环</b>：模型里没有这些概念——{@link Flow} 只有一条
 *       {@code steps} 列表，没有 edges、没有条件、没有跳转字段。所以这一类**由结构保证**，
 *       不需要运行时校验；一旦 {@code Flow} 的字段集合发生变化（比如又加回了条件），这条结论要重新评估。</li>
 *   <li><b>设备能力匹配</b>：配置期不涉及能力（§7），"选的真机支不支持这些动作"在部署时判。</li>
 *   <li><b>要不要下沉到终端</b>：那是 M5 的编译期判定。</li>
 * </ul>
 *
 * <h2>未知一律不报</h2>
 * <p>动作的参数契约归 M7，目前只有平台自带的 {@code ai.stt} / {@code ai.tts} 有声明
 * （见 {@link ActionContractSource}）。契约未知时**跳过**类型判定，而不是当成"你用错了"——
 * 假错误会把真错误淹掉，而用户无法区分两者。</p>
 */
@Component
public class BusinessConfigChecker implements ConfigGate {

    /** 终端整机上同时只有一套主视图生效，scene 上限 8（R12）。 */
    public static final int SCENE_QUOTA = 8;

    private final SectionTypeCatalog sectionTypes;
    private final ActionContractSource contracts;

    public BusinessConfigChecker(SectionTypeCatalog sectionTypes, ActionContractSource contracts) {
        this.sectionTypes = sectionTypes;
        this.contracts = contracts;
    }

    /**
     * 校验上下文：配置期拿不到的信息由它带进来。
     *
     * @param occupiedLocal  该业务要装的那台设备上**别的业务**已经占掉的 scene 数
     * @param occupiedTarget 对端设备上别的业务已占掉的 scene 数
     * @param menuNativeKeys 被菜单模板拿走、不可绑规则的按键；空则用终端约定
     */
    public record Context(int occupiedLocal, int occupiedTarget, Set<String> menuNativeKeys) {

        /** 配置期（还没有真机）：不累加其他业务，菜单按键按终端约定。 */
        public static final Context CONFIG_TIME =
                new Context(0, 0, MenuNativeInputs.CONTRACT_KEYS);

        public Context {
            menuNativeKeys = menuNativeKeys == null || menuNativeKeys.isEmpty()
                    ? MenuNativeInputs.CONTRACT_KEYS
                    : Collections.unmodifiableSet(new LinkedHashSet<>(menuNativeKeys));
        }

        public static Context atConfigTime() {
            return CONFIG_TIME;
        }

        /** 带整机记账的上下文。 */
        public static Context withOccupancy(int occupiedLocal, int occupiedTarget) {
            return new Context(occupiedLocal, occupiedTarget, MenuNativeInputs.CONTRACT_KEYS);
        }
    }

    /**
     * 校验结果。
     *
     * @param problems 问题清单（ERROR 与 WARNING 混在一起，按发现顺序）
     * @param facts    可判定的事实：各槽位占几格、值名字空间、是否用到对端……
     *                 它们不是"校验结论"而是"校验依据"，编辑器预览与排障都要用
     */
    public record Result(List<ConfigProblem> problems, Map<String, Object> facts) {

        /** **只有 ERROR 才阻止部署**——WARNING 是提醒（孤儿界面、对端声明了没用上）。 */
        public boolean ok() {
            return errors().isEmpty();
        }

        public List<ConfigProblem> errors() {
            return problems.stream().filter(ConfigProblem::isError).toList();
        }

        public List<ConfigProblem> warnings() {
            return problems.stream().filter(problem -> !problem.isError()).toList();
        }

        public List<String> messages() {
            return problems.stream().map(ConfigProblem::toString).toList();
        }

        public List<Map<String, Object>> problemMaps() {
            return problems.stream().map(ConfigProblem::toMap).toList();
        }

        /** 机器可读整体形态：编辑器一次拿到"结论 + 依据"。 */
        public Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("ok", ok());
            map.put("errorCount", errors().size());
            map.put("warningCount", warnings().size());
            map.put("problems", problemMaps());
            map.put("facts", facts);
            return map;
        }
    }

    /** 配置期校验：不累加其他业务占用的 scene。 */
    public Result check(BusinessDefinition definition) {
        return check(definition, Context.CONFIG_TIME);
    }

    /**
     * 配置门禁（{@link ConfigGate}）：冻结 / 下发之前必须过。
     *
     * <p>用配置期口径（占用 0）——门禁回答的是"这份定义本身立不立得住"，
     * "这台机器还装不装得下"是部署时的问题，它由额度那条 ERROR 在带占用校验时给出。</p>
     */
    @Override
    public List<ConfigProblem> blockers(BusinessDefinition definition) {
        return check(definition, Context.CONFIG_TIME).errors();
    }

    /**
     * 完整校验。
     *
     * @param definition 已经被编解码往返过的定义（编辑器保存后的形态）
     * @param context    整机占用与菜单按键
     */
    public Result check(BusinessDefinition definition, Context context) {
        Context effective = context == null ? Context.CONFIG_TIME : context;
        List<ConfigProblem> problems = new ArrayList<>();

        // 1. 三处目录各自查自己看得见的（引用面不重复走）
        TriggerCatalog.Compilation triggers = TriggerCatalog.compile(definition);
        problems.addAll(triggers.problems());
        UiCatalog.Compilation uis = UiCatalog.compile(definition, sectionTypes);
        problems.addAll(uis.problems());
        ScreenPlan.Result screens = ScreenPlan.compile(definition);
        problems.addAll(screens.problems());

        // 2. 值的名字空间：产出位置 + 类型契约（M4.1 / M4.2）
        ValueTable values = ValueTable.build(definition, contracts);
        problems.addAll(values.problems());
        problems.addAll(checkReferences(definition, values, uis.catalog()));
        problems.addAll(checkUnused(values));

        // 3. 槽位与界面归属（M4.4）
        problems.addAll(checkSlots(definition));

        // 4. scene 额度与菜单冲突（M4.3）
        Map<DeviceRole, List<String>> sceneFlows = SceneBudget.sceneFlows(definition);
        problems.addAll(checkScenes(definition, uis.catalog(), sceneFlows, effective));

        return new Result(problems, facts(definition, values, sceneFlows, effective));
    }

    // ── M4.1 / M4.2 值引用与类型 ─────────────────────────────────────────────

    private List<ConfigProblem> checkReferences(BusinessDefinition definition, ValueTable values,
                                                UiCatalog uiCatalog) {
        List<ConfigProblem> problems = new ArrayList<>();
        List<Flow> flows = definition.flows();
        for (int flowIndex = 0; flowIndex < flows.size(); flowIndex++) {
            Flow flow = flows.get(flowIndex);
            List<FlowStep> steps = flow.steps();
            for (int stepIndex = 0; stepIndex < steps.size(); stepIndex++) {
                FlowStep step = steps.get(stepIndex);

                // 动作入参：引用才判；字面量是用户直接写的值，没有类型契约可言
                for (Map.Entry<String, ValueArgument> parameter : step.with().entrySet()) {
                    ValueArgument argument = parameter.getValue();
                    if (argument == null || !argument.isReference()) {
                        continue;
                    }
                    String location = "flows[" + flowIndex + "].steps[" + stepIndex + "].with."
                            + parameter.getKey();
                    ValueType expected = contracts.parameter(step.action(), parameter.getKey()).orElse(null);
                    problems.addAll(resolve(flow, values, stepIndex, location,
                            argument.reference(), expected));
                }

                // 界面字段绑定：期望类型来自模板字段（§4：值在"显示它的那一步"绑定）
                if (step.isUiShow()) {
                    problems.addAll(checkBind(values, uiCatalog, flow, step, flowIndex, stepIndex));
                }
            }
        }
        return problems;
    }

    /**
     * 界面绑定的两件事：字段在不在（模板说了算），以及值类型对不对。
     *
     * <p>模板不在平台目录里时**不做字段级判定**：{@link UiCatalog} 已经报了"模板不存在"，
     * 再对着一份不认识的字段表报一串"这个字段也没有"只会把真正的错误埋掉。</p>
     */
    private List<ConfigProblem> checkBind(ValueTable values, UiCatalog uiCatalog, Flow flow,
                                          FlowStep step, int flowIndex, int stepIndex) {
        List<ConfigProblem> problems = new ArrayList<>();
        String location = "flows[" + flowIndex + "].steps[" + stepIndex + "]";
        String uiKey = step.ui() == null ? null : step.ui().trim();
        if (uiKey == null || uiKey.isEmpty()) {
            problems.add(ConfigProblem.error(ConfigProblem.Codes.UI_MISSING, location + ".ui",
                    "一个界面 key", "空", "显示界面的步骤必须说明显示哪个界面"));
            return problems;
        }
        UiCatalog.UiEntry ui = uiCatalog.byKey(uiKey).orElse(null);
        if (ui == null || sectionTypes == null) {
            return problems;
        }
        SectionTypeCatalog.SectionTypeDef template = sectionTypes.get(ui.template() == null
                ? "" : ui.template().trim()).orElse(null);
        if (template == null) {
            return problems;
        }
        Map<String, SectionTypeCatalog.SectionFieldDef> fields = new LinkedHashMap<>();
        for (SectionTypeCatalog.SectionFieldDef field : template.displayFields()) {
            fields.put(field.name(), field);
        }

        for (Map.Entry<String, ValueReference> binding : step.bind().entrySet()) {
            String fieldName = binding.getKey();
            ValueReference reference = binding.getValue();
            if (reference == null) {
                continue;
            }
            String fieldLocation = "flows[" + flowIndex + "].steps[" + stepIndex + "].bind." + fieldName;
            SectionTypeCatalog.SectionFieldDef field = fields.get(fieldName);
            if (field == null) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.UI_FIELD_UNKNOWN, fieldLocation,
                        "模板 " + ui.template() + " 的字段之一（可选：" + fields.keySet() + "）", fieldName,
                        "改成这个模板真实存在的字段名——字段名写错时终端会当作没绑，界面上就是空的"));
                continue;
            }
            if (!field.parameterizable()) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.UI_FIELD_NOT_PARAMETERIZABLE, fieldLocation,
                        "可绑定运行期值的字段", fieldName + " 只能写字面值",
                        "把值写死在这个界面上，或换一个允许绑定的字段"));
                continue;
            }
            problems.addAll(resolve(flow, values, stepIndex, fieldLocation, reference,
                    valueTypeOf(field.type())));
        }
        return problems;
    }

    /**
     * 一个引用能不能用。
     *
     * <p>三件事按顺序判，因为它们的**修法完全不同**：名字不存在（拼写 / 少一步产出）、
     * 值在别的环节里（跨环节引用不成立）、值还没产出（挪步骤）。把它们合成一句"引用无效"，
     * 用户就得自己去翻是哪一种。</p>
     */
    private List<ConfigProblem> resolve(Flow flow, ValueTable values, int useIndex, String location,
                                        ValueReference reference, ValueType expected) {
        String printed = reference.wire();
        Optional<ValueTable.Entry> found = values.find(flow.key(), reference.name());
        if (found.isEmpty()) {
            Optional<String> otherFlow = values.otherFlowProducing(flow.key(), reference.name());
            if (otherFlow.isPresent()) {
                return List.of(ConfigProblem.error(ConfigProblem.Codes.REFERENCE_CROSS_FLOW, location,
                        "本环节内可用的值", printed + " 产出于环节「" + otherFlow.get() + "」",
                        "值只在本次交互内可见，不能跨环节引用——把产出它的步骤搬进本环节，"
                                + "或在本环节里重新产出一次"));
            }
            return List.of(ConfigProblem.error(ConfigProblem.Codes.REFERENCE_UNRESOLVED, location,
                    "一个已声明的值（步骤产出，或用触发器交给环节的值）",
                    printed + " 在本环节内没有声明",
                    "检查拼写；或先加一步产出它（产出的名字就是这段引用名）"));
        }

        ValueTable.Entry entry = found.get();
        if (!entry.fromTrigger() && entry.stepIndex() >= useIndex) {
            return List.of(ConfigProblem.error(ConfigProblem.Codes.REFERENCE_BEFORE_PRODUCED, location,
                    "在第 " + (useIndex + 1) + " 步之前产出",
                    printed + " 在第 " + (entry.stepIndex() + 1) + " 步才产出（" + entry.origin() + "）",
                    "把用它的这一步移到产出之后——在产生位置之前用不了（R26）"));
        }

        if (expected == null || !entry.typeKnown() || entry.type() == expected) {
            return List.of();
        }
        String want = expected.id();
        String actual = entry.type().id();
        if (ValueType.convertible(entry.type(), expected)) {
            String converter = entry.type() == ValueType.AUDIO
                    ? PlatformActionContracts.AI_STT
                    : PlatformActionContracts.AI_TTS;
            return List.of(ConfigProblem.convertible(ConfigProblem.Codes.TYPE_MISMATCH, location, want, actual,
                    "这里要 " + want + "，拿到的是 " + actual + "；插入一步 " + converter
                            + " 转换即可（转换是普通步骤，可删可换，R13）",
                    converter));
        }
        return List.of(ConfigProblem.error(ConfigProblem.Codes.TYPE_MISMATCH, location, want, actual,
                "这里要 " + want + "，拿到的是 " + actual + "（" + printed + "）；"
                        + "只有 text ↔ audio 可以插入转换，这一对不行——换一个参数，或换一个产出"));
    }

    /** 产出 / 触发器值登记了却没人用。不是错误，但"配了不用"值得让编辑器看见。 */
    private List<ConfigProblem> checkUnused(ValueTable values) {
        List<ConfigProblem> problems = new ArrayList<>();
        for (ValueTable.Entry entry : values.unused()) {
            if (entry.fromTrigger()) {
                problems.add(ConfigProblem.warning(ConfigProblem.Codes.TRIGGER_VALUE_UNUSED, entry.origin(),
                        "被本环节的步骤引用", entry.name() + " 从来没用过",
                        "要么在步骤里用上它，要么从触发器里去掉——外部调用要多给一个值，多给的会被拒绝"));
            } else {
                problems.add(ConfigProblem.warning(ConfigProblem.Codes.REFERENCE_UNUSED, entry.origin(),
                        "被至少一处引用", entry.name() + " 产出了却没人用",
                        "要么用上它，要么去掉产出——产出了不用通常是漏了一步"));
            }
        }
        return problems;
    }

    // ── M4.4 槽位与界面归属 ──────────────────────────────────────────────────

    private List<ConfigProblem> checkSlots(BusinessDefinition definition) {
        List<ConfigProblem> problems = new ArrayList<>();
        boolean declaresLocal = definition.devices().declaresLocal();
        boolean declaresTarget = definition.devices().declaresTarget();

        if (!declaresLocal) {
            problems.add(ConfigProblem.error(ConfigProblem.Codes.LOCAL_SLOT_MISSING, "devices.local",
                    "本机槽位（必填锚点）", "未声明",
                    "本机是必填的锚点——没有它，配置里的每一步都不知道作用在哪台设备上"));
        }

        List<Flow> flows = definition.flows();
        for (int flowIndex = 0; flowIndex < flows.size(); flowIndex++) {
            Flow flow = flows.get(flowIndex);
            List<FlowStep> steps = flow.steps();
            for (int stepIndex = 0; stepIndex < steps.size(); stepIndex++) {
                FlowStep step = steps.get(stepIndex);
                if (step.target() == null) {
                    continue;
                }
                String location = "flows[" + flowIndex + "].steps[" + stepIndex + "].target";
                if (step.target() == DeviceRole.TARGET && !declaresTarget) {
                    problems.add(ConfigProblem.error(ConfigProblem.Codes.TARGET_NOT_DECLARED, location,
                            "已声明的对端槽位（devices.target）", "这一步要对端执行，但业务没有声明对端",
                            "在 devices 里声明对端槽位（用到对端时才需要它，§7），或把这一步改回本机"));
                }
                if (step.isUiShow() && step.ui() != null && !step.ui().isBlank()) {
                    Optional<UiResource> ui = definition.ui(step.ui());
                    if (ui.isPresent() && ui.get().owner() != step.target()) {
                        problems.add(ConfigProblem.error(ConfigProblem.Codes.UI_OWNER_MISMATCH, location,
                                "与要显示的界面归属一致（「" + ui.get().owner().id() + "」）",
                                "这一步要对「" + step.target().id() + "」显示归属为「"
                                        + ui.get().owner().id() + "」的界面 " + step.ui(),
                                "界面的归属与步骤的目标必须一致：改界面的 owner，或改这一步的目标"));
                    }
                }
            }
        }

        List<UiResource> uis = definition.uis();
        for (int index = 0; index < uis.size(); index++) {
            UiResource resource = uis.get(index);
            if (resource.owner() == DeviceRole.TARGET && !declaresTarget) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.TARGET_NOT_DECLARED, "uis[" + index + "].owner",
                        "已声明的对端槽位（devices.target）", "这个界面归属对端，但业务没有声明对端",
                        "在 devices 里声明对端槽位，或把界面的归属改成本机"));
            }
        }

        // target_unused 的判据不能用 usesTarget()：它把"声明了"也算"用到"（那是"单设备形态下
        // 对端相关的东西全部不出现"的口径）。这里问的是"有没有哪个步骤目标、哪个界面归属
        // 真的是对端"——声明了却哪儿都没用，才值得提醒可以省掉。
        boolean targetActuallyUsed = flows.stream()
                .anyMatch(flow -> flow.deviceTargets().contains(DeviceRole.TARGET))
                || definition.uis().stream().anyMatch(resource -> resource.ownedBy(DeviceRole.TARGET));
        if (declaresTarget && !targetActuallyUsed) {
            problems.add(ConfigProblem.warning(ConfigProblem.Codes.TARGET_UNUSED, "devices.target",
                    "对端被某处用到（步骤目标或界面归属）", "声明了对端槽位却没有任何地方用到",
                    "去掉对端槽位——单设备形态下对端相关的东西全部不出现（§7）"));
        }
        if (definition.mirror() && definition.devices().isSingleDevice()) {
            problems.add(ConfigProblem.warning(ConfigProblem.Codes.MIRROR_INEFFECTIVE, "mirror",
                    "双设备形态", "单设备形态下镜像自动失效（没有可互换的对象，R23）",
                    "想去掉这条提醒就把 mirror 关掉；它不影响下发"));
        }
        return problems;
    }

    // ── M4.3 scene 额度与菜单冲突 ────────────────────────────────────────────

    private List<ConfigProblem> checkScenes(BusinessDefinition definition, UiCatalog uiCatalog,
                                            Map<DeviceRole, List<String>> sceneFlows, Context context) {
        List<ConfigProblem> problems = new ArrayList<>(checkMenu(definition, uiCatalog, context));

        if (definition.devices().declaresLocal()) {
            problems.addAll(quota(DeviceRole.LOCAL, sceneFlows, context.occupiedLocal()));
        }
        if (definition.devices().declaresTarget()) {
            problems.addAll(quota(DeviceRole.TARGET, sceneFlows, context.occupiedTarget()));
        }
        return problems;
    }

    /**
     * 整机记账：**已占用 + 本业务 ≤ 8**。
     *
     * <p>只报总数不够用，所以 {@code actual} 把"本业务占了几格、别的业务占了几格"写清楚——
     * 用户要决定的通常是"是我少配一个环节，还是先把别的业务卸掉"。</p>
     */
    private List<ConfigProblem> quota(DeviceRole role, Map<DeviceRole, List<String>> sceneFlows, int occupied) {
        int mine = SceneBudget.count(sceneFlows, role);
        if (mine + occupied <= SCENE_QUOTA) {
            return List.of();
        }
        return List.of(ConfigProblem.error(ConfigProblem.Codes.SCENE_QUOTA_EXCEEDED, "flows",
                "整机上 ≤ " + SCENE_QUOTA + " 个 scene（当前已占用 " + occupied + "，本业务可用 "
                        + Math.max(0, SCENE_QUOTA - occupied) + "）",
                role.id() + " 上本业务占 " + mine + " + 已占用 " + occupied + " = " + (mine + occupied),
                "带规则的每个环节在设备上占一格 scene（§15.7）：减少这个业务在"
                        + role.id() + " 上的环节，或先卸掉同机其他业务"));
    }

    /**
     * 菜单冲突预检（§4.1）。
     *
     * <p>判据来自终端：菜单模板的视图带着一个绑了原生按键的规则组下发时，终端整次拒绝
     * （{@code ui_rule_conflict}，见 {@link MenuNativeInputs}）。这里提前拦住，
     * 用户看到的就不再是"部署失败"而是一条能点进去的错。</p>
     */
    private List<ConfigProblem> checkMenu(BusinessDefinition definition, UiCatalog uiCatalog, Context context) {
        List<ConfigProblem> problems = new ArrayList<>();
        List<Flow> flows = definition.flows();
        for (int flowIndex = 0; flowIndex < flows.size(); flowIndex++) {
            Flow flow = flows.get(flowIndex);
            FlowEntry entry = flow.entry();
            if (entry == null || !entry.isDevice() || entry.interaction() == null) {
                continue;
            }
            UiCatalog.UiEntry ui = entry.ui() == null ? null : uiCatalog.byKey(entry.ui()).orElse(null);
            if (ui == null || !MenuNativeInputs.isMenuTemplate(ui.template())) {
                continue;
            }
            if (context.menuNativeKeys().contains(entry.interaction().trim())) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.MENU_NATIVE_CONFLICT,
                        "flows[" + flowIndex + "].entry.interaction",
                        "一个没有被菜单模板占用的交互点（被占用的有：" + context.menuNativeKeys() + "）",
                        entry.interaction() + " 挂在菜单模板 " + ui.template() + " 上",
                        "这个按键被菜单自己拿去导航了，绑上规则后终端会以 ui_rule_conflict 拒绝整次下发；"
                                + "换一个交互点，或把这个环节的屏幕换成非菜单模板"));
            }
        }
        return problems;
    }

    // ── 事实 ───────────────────────────────────────────────────────────────

    private Map<String, Object> facts(BusinessDefinition definition, ValueTable values,
                                      Map<DeviceRole, List<String>> sceneFlows, Context context) {
        Map<String, Object> facts = new LinkedHashMap<>();
        facts.put("businessId", definition.id());
        facts.put("flows", definition.flows().stream().map(Flow::key).toList());
        facts.put("uis", definition.uis().stream().map(UiResource::key).toList());

        Map<String, Object> scenes = new LinkedHashMap<>();
        scenes.put(DeviceRole.LOCAL.id(), sceneFact(sceneFlows, DeviceRole.LOCAL, context.occupiedLocal()));
        scenes.put(DeviceRole.TARGET.id(), sceneFact(sceneFlows, DeviceRole.TARGET, context.occupiedTarget()));
        facts.put("scenes", scenes);
        facts.put("sceneQuota", SCENE_QUOTA);

        facts.put("usesTarget", definition.usesTarget());
        facts.put("mirror", definition.mirror());
        facts.put("mirrorEffective", definition.mirrorEffective());
        facts.put("menuNativeKeys", new ArrayList<>(context.menuNativeKeys()));
        facts.put("values", values.toMap());
        return facts;
    }

    private Map<String, Object> sceneFact(Map<DeviceRole, List<String>> sceneFlows, DeviceRole role, int occupied) {
        Map<String, Object> fact = new LinkedHashMap<>();
        List<String> flows = sceneFlows.getOrDefault(role, List.of());
        fact.put("flows", flows);
        fact.put("count", flows.size());
        fact.put("occupiedByOthers", occupied);
        fact.put("total", flows.size() + occupied);
        fact.put("limit", SCENE_QUOTA);
        return fact;
    }

    /** Section 字段类型 → 值契约类型。**只有这三种能对上**，其余字段不接受运行期值。 */
    private static ValueType valueTypeOf(String sectionFieldType) {
        if (sectionFieldType == null) {
            return null;
        }
        return switch (sectionFieldType.trim().toLowerCase()) {
            case "string" -> ValueType.TEXT;
            case "int" -> ValueType.NUMBER;
            case "array" -> ValueType.SERIES;
            default -> null;
        };
    }
}
