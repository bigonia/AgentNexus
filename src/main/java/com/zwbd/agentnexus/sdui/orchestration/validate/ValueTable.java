package com.zwbd.agentnexus.sdui.orchestration.validate;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 值名字空间：**"在环节的第几步，有哪些值可用，它们各是什么类型"**。
 *
 * <h2>它同时回答三件事，而这三件事过去靠三处各自猜</h2>
 * <ol>
 *   <li><b>引用可解析</b>（M4.1）：{@code @capture.audio} 到底存不存在；
 *       不存在时还能分清"压根没声明"（{@link ConfigProblem.Codes#REFERENCE_UNRESOLVED}）与
 *       "在别的环节里声明了"（{@link ConfigProblem.Codes#REFERENCE_CROSS_FLOW}）——两者给用户的提示完全不同。</li>
 *   <li><b>产出位置</b>（R26）：这个名字是**第几步**产出的。用它和"第几步在用"比较，
 *       就能报出"这个值在这里还用不了"，而不是等到真机上取值取到 {@code null}。</li>
 *   <li><b>类型契约</b>（M4.2）：这个名字是什么种类，供与动作入参的期望类型比对。</li>
 * </ol>
 *
 * <h2>为什么产出位置用"步骤下标"而不是布尔</h2>
 * <p>R26 要求报错能说清"在产生位置之前引用"。只说"不可用"会让用户猜；下标能直接落成
 * "在第 4 步引用，但它在第 5 步才产出"。因此触发器交给环节的值统一记
 * {@link #FROM_TRIGGER}（在第一步之前就可用），而不是记 0——记 0 会让"第一步引用触发器值"
 * 与"第一步引用自己产出的值"变成同一种情况，而后者是错的。</p>
 *
 * <h2>两个名字空间是同一套</h2>
 * <p>触发器值 {@code @<环节key>.<值名>} 与步骤产出 {@code @<产出名>} 共用一个作用域，
 * 因此重名会被在这里报出来。旧实现把"产出注册"和"参数取值"分在两处（一个写、一个读），
 * 重名时后写的静默覆盖先写的，现象是"用起来不对劲"。</p>
 */
public final class ValueTable {

    /** 产出下标：{@code -1} 表示"由触发器交给环节"，在第一步之前就可用。 */
    public static final int FROM_TRIGGER = -1;

    /**
     * 一个可用值。
     *
     * @param name     引用名（**不含前导 {@code @}**）
     * @param type     值种类；契约未声明或类型名写错时为 {@code null}（此时不做类型判定）
     * @param stepIndex 产出它的步骤下标；{@link #FROM_TRIGGER} 表示由触发器交给环节
     * @param flowKey  所在环节
     * @param origin   产出位置的可读路径（{@code flows[1].steps[0].produces.audio}）
     */
    public record Entry(String name, ValueType type, int stepIndex, String flowKey, String origin) {

        public boolean fromTrigger() {
            return stepIndex == FROM_TRIGGER;
        }

        public boolean typeKnown() {
            return type != null;
        }
    }

    private final Map<String, Map<String, Entry>> byFlow;
    private final Map<String, String> ownerFlowByName;
    private final Set<String> used;
    private final List<ConfigProblem> problems;

    private ValueTable(Map<String, Map<String, Entry>> byFlow,
                       Map<String, String> ownerFlowByName,
                       Set<String> used,
                       List<ConfigProblem> problems) {
        this.byFlow = byFlow;
        this.ownerFlowByName = ownerFlowByName;
        this.used = used;
        this.problems = List.copyOf(problems);
    }

    /**
     * 扫描定义，建立名字空间。
     *
     * <p>产出名重复**不在这里抛异常**：它是一条配置错误，要和其他错误一起报给编辑器，
     * 而不是让整个校验中断（校验器一挂，用户只能看到第一处错误）。</p>
     */
    public static ValueTable build(BusinessDefinition definition, ActionContractSource contracts) {
        Map<String, Map<String, Entry>> byFlow = new LinkedHashMap<>();
        Map<String, String> ownerFlowByName = new LinkedHashMap<>();
        Set<String> used = new LinkedHashSet<>();
        List<ConfigProblem> problems = new ArrayList<>();

        for (int flowIndex = 0; flowIndex < definition.flows().size(); flowIndex++) {
            Flow flow = definition.flows().get(flowIndex);
            Map<String, Entry> scope = new LinkedHashMap<>();
            collectTriggerValues(flow, flowIndex, scope, problems);
            collectStepOutputs(flow, flowIndex, scope, contracts, problems);
            collectUsage(flow, used);
            byFlow.put(flow.key(), scope);
            scope.forEach((name, entry) -> ownerFlowByName.putIfAbsent(name, entry.flowKey()));
        }

        return new ValueTable(byFlow, ownerFlowByName, used, problems);
    }

    /** 触发器交给环节的值：命名空间里它们已经登记。 */
    private static void collectTriggerValues(Flow flow, int flowIndex, Map<String, Entry> scope,
                                             List<ConfigProblem> problems) {
        FlowEntry entry = flow.entry();
        if (entry == null || !entry.isExternal()) {
            return;
        }
        // 原始类型名在这里才解析（无损往返要求 FlowEntry 存"写下的名字"，
        // 解析推迟到这一刻，写错的名字才能既存得住又被报出来）
        entry.valueTypes().forEach((valueName, type) -> {
            String origin = "flows[" + flowIndex + "].entry.values." + valueName;
            if (type == null) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.REFERENCE_TYPE_UNKNOWN, origin,
                        "text / number / series / image / audio 之一",
                        "写下的类型名是 " + entry.values().get(valueName) + "，无法识别",
                        "改成五种值契约之一（触发器的值只能是这五种）"));
            }
            String name = entry.valueReference(flow.key(), valueName).name();
            scope.put(name, new Entry(name, type, FROM_TRIGGER, flow.key(), origin));
        });
    }

    private static void collectStepOutputs(Flow flow, int flowIndex, Map<String, Entry> scope,
                                          ActionContractSource contracts, List<ConfigProblem> problems) {
        List<FlowStep> steps = flow.steps();
        for (int stepIndex = 0; stepIndex < steps.size(); stepIndex++) {
            FlowStep step = steps.get(stepIndex);
            for (Map.Entry<String, ValueReference> produced : step.produces().entrySet()) {
                String slot = produced.getKey();
                ValueReference reference = produced.getValue();
                if (reference == null) {
                    continue;
                }
                String origin = "flows[" + flowIndex + "].steps[" + stepIndex + "].produces." + slot;
                String name = reference.name();
                Entry existing = scope.get(name);
                if (existing != null) {
                    problems.add(ConfigProblem.error(ConfigProblem.Codes.REFERENCE_DUPLICATED, origin,
                            "业务内唯一的产出名",
                            "@" + name + " 已经由 " + existing.origin() + " 产出",
                            "换一个产出名——重复产出会让后一次悄悄覆盖前一次，引用它的步骤拿到的是别人"));
                    continue;
                }
                ValueType type = contracts == null ? null : contracts.output(step.action(), slot).orElse(null);
                scope.put(name, new Entry(name, type, stepIndex, flow.key(), origin));
            }
        }
    }

    /** 记录被引用过的名字——{@code reference_unused} 的反面。 */
    private static void collectUsage(Flow flow, Set<String> used) {
        for (FlowStep step : flow.steps()) {
            for (ValueArgument argument : step.with().values()) {
                if (argument != null && argument.isReference()) {
                    used.add(argument.reference().name());
                }
            }
            for (ValueReference reference : step.bind().values()) {
                if (reference != null) {
                    used.add(reference.name());
                }
            }
        }
    }

    /** 某个环节的值名字空间（名字 → 条目）。 */
    public Map<String, Entry> of(String flowKey) {
        Map<String, Entry> scope = byFlow.get(flowKey);
        return scope == null ? Map.of() : Collections.unmodifiableMap(scope);
    }

    public Optional<Entry> find(String flowKey, String name) {
        if (name == null) {
            return Optional.empty();
        }
        Map<String, Entry> scope = byFlow.get(flowKey);
        return scope == null ? Optional.empty() : Optional.ofNullable(scope.get(name));
    }

    /**
     * 这个名字是不是**别的环节**产出的。
     *
     * <p>值只在本次交互内可见，跨环节引用不成立（业务模型 §8.4「不支持跨触发器传参」）。
     * 但"别的环节里有这个名字"与"这个名字根本不存在"对用户是两条完全不同的线索，
     * 所以要分得出来。</p>
     */
    public Optional<String> otherFlowProducing(String flowKey, String name) {
        if (name == null) {
            return Optional.empty();
        }
        String owner = ownerFlowByName.get(name);
        return owner != null && !owner.equals(flowKey) ? Optional.of(owner) : Optional.empty();
    }

    /** 产出名重复的问题（由 {@link #build} 收集）。 */
    public List<ConfigProblem> problems() {
        return problems;
    }

    /** 登记了却没人引用的值。 */
    public List<Entry> unused() {
        List<Entry> result = new ArrayList<>();
        byFlow.values().forEach(scope -> scope.values().stream()
                .filter(entry -> !used.contains(entry.name()))
                .forEach(result::add));
        return result;
    }

    /** 机器可读形态，进调试响应与编辑器的资源抽屉。 */
    public Map<String, Object> toMap() {
        Map<String, Object> result = new LinkedHashMap<>();
        byFlow.forEach((flowKey, scope) -> {
            List<Map<String, Object>> entries = new ArrayList<>();
            scope.values().forEach(entry -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", "@" + entry.name());
                item.put("type", entry.type() == null ? null : entry.type().id());
                item.put("fromTrigger", entry.fromTrigger());
                item.put("stepIndex", entry.fromTrigger() ? null : entry.stepIndex());
                item.put("origin", entry.origin());
                item.put("used", used.contains(entry.name()));
                entries.add(item);
            });
            result.put(flowKey, entries);
        });
        return result;
    }
}
