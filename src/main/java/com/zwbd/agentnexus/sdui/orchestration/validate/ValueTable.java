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

/** 业务内资源声明与类型契约；资源在所有环节中可引用。 */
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
    record Entry(String name, ValueType type, int stepIndex, String flowKey, String origin) {

        public boolean fromTrigger() {
            return stepIndex == FROM_TRIGGER;
        }

        public boolean typeKnown() {
            return type != null;
        }
    }

    /** Stable machine-readable fact projection; arbitrary values themselves do not appear here. */
    public record Fact(String name, String type, boolean fromTrigger, Integer stepIndex,
                       String origin, boolean used) { }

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
            scope.forEach((name, entry) -> {
                String owner = ownerFlowByName.putIfAbsent(name, entry.flowKey());
                if (owner != null) problems.add(ConfigProblem.error(ConfigProblem.Codes.REFERENCE_DUPLICATED,
                        entry.origin(), "业务内唯一的资源引用", "@" + name + " 已在环节 " + owner + " 声明", "修改资源名称"));
            });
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
                        "text / number / boolean / series / image / audio 之一",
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
                if ("audio.record".equals(step.action()) && !"result".equals(slot)) {
                    problems.add(ConfigProblem.error("action_output_unknown", origin,
                            "result（统一采集产物）", slot, "将采集输出合并为 result，并更新消费者引用"));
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
            for (ValueArgument argument : step.bind().values()) {
                if (argument != null && argument.isReference()) {
                    used.add(argument.reference().name());
                }
            }
        }
    }

    /** 某个环节的值名字空间（名字 → 条目）。 */
    Map<String, Entry> of(String flowKey) {
        Map<String, Entry> scope = byFlow.get(flowKey);
        return scope == null ? Map.of() : Collections.unmodifiableMap(scope);
    }

    Optional<Entry> find(String flowKey, String name) {
        if (name == null) {
            return Optional.empty();
        }
        return byFlow.values().stream().map(scope -> scope.get(name)).filter(java.util.Objects::nonNull).findFirst();
    }

    /**
     * 这个名字是不是**别的环节**产出的。
     *
     * <p>值只在本次交互内可见，跨环节引用不成立（业务模型 §8.4「不支持跨触发器传参」）。
     * 但"别的环节里有这个名字"与"这个名字根本不存在"对用户是两条完全不同的线索，
     * 所以要分得出来。</p>
     */
    Optional<String> otherFlowProducing(String flowKey, String name) {
        if (name == null) {
            return Optional.empty();
        }
        String owner = ownerFlowByName.get(name);
        return owner != null && !owner.equals(flowKey) ? Optional.of(owner) : Optional.empty();
    }

    /** 产出名重复的问题（由 {@link #build} 收集）。 */
    List<ConfigProblem> problems() {
        return problems;
    }

    /** 登记了却没人引用的值。 */
    List<Entry> unused() {
        List<Entry> result = new ArrayList<>();
        byFlow.values().forEach(scope -> scope.values().stream()
                .filter(entry -> !used.contains(entry.name()))
                .forEach(result::add));
        return result;
    }

    /** Machine-readable facts grouped by flow key (dynamic keys are definition identifiers). */
    public Map<String, List<Fact>> factsByFlow() {
        Map<String, List<Fact>> result = new LinkedHashMap<>();
        byFlow.forEach((flowKey, scope) -> result.put(flowKey, scope.values().stream()
                .map(entry -> new Fact("@" + entry.name(), entry.type() == null ? null : entry.type().id(),
                        entry.fromTrigger(), entry.fromTrigger() ? null : entry.stepIndex(), entry.origin(),
                        used.contains(entry.name())))
                .toList()));
        return Collections.unmodifiableMap(result);
    }
}
