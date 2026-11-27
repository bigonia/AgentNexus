package com.zwbd.agentnexus.sdui.orchestration.ui;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 环节的**屏幕声明**编译结果。
 *
 * <h2>为什么"屏幕"要单独算一遍</h2>
 * <p>R15：每个环节都要声明"屏幕上是什么"，因为**规则组不能单独激活，必须随一次视图下发**
 * （终端协议硬约束）。但"屏幕上是什么"在配置里**不是一个字段**（业务模型 §15.8）：</p>
 * <ul>
 *   <li>设备触发器的屏幕 = 它挂着的那个界面（{@code entry.ui}）；</li>
 *   <li>步骤里出现 {@code ui.show} 就切到那个界面；</li>
 *   <li>都没有就意味着**沿用当前**——编辑器上那个 {@code [沿用当前]} 控件不落字段。</li>
 * </ul>
 * <p>于是"这个环节在屏幕上是什么"必须从这三处推出来，且**只有一个地方推**。这就是本类。
 * 编辑器的预览、M5 的下发、M9 的排障都读它，而不是各自再推一遍——推两遍必然有分歧。</p>
 *
 * <h2>为什么入口屏幕取"第一个 ui.show"而不是最后一个</h2>
 * <p>本类回答的是"**进入**这个环节时屏幕是什么"。步骤按序执行，后面的 {@code ui.show} 是流程中途
 * 的切页；把它当入口屏幕会让"先做三件事再切页"的环节在视图上看起来一开始就在目标页，
 * 而平台上显示的与设备上实际发生的对不上。</p>
 */
public final class ScreenPlan {

    /** 屏幕声明的三种形态。 */
    public enum Kind {

        /**
         * 沿用当前：**重推同一界面 + 换本环节的规则组**。
         *
         * <p>它对应 {@code PrimaryViewPublisher.reactivateScene} 那一条路径——屏幕外观不变、规则换掉。
         * 之所以必须"重推"，是因为规则组不能单独激活（见类注释）。</p>
         */
        REUSE,

        /** 切到某个界面：本环节在入口处要显示的界面资源。 */
        SWITCH,

        /**
         * 纯平台环节：没有任何设备侧步骤，因此**可以完全没有界面**（R15）。
         *
         * <p>它与 {@link #REUSE} 的区别很重要：{@code NONE} 表示"这个环节不该动屏幕"，
         * {@code REUSE} 表示"这个环节要动屏幕，但内容与当前一致"。混成一种会让编译期在下发时
         * 对纯平台环节也去重推视图，把用户正在看的界面打断一次。</p>
         */
        NONE
    }

    /**
     * 一个环节的屏幕声明。
     *
     * @param uiKey 仅 {@link Kind#SWITCH}：要显示的界面 key
     * @param owner 仅 {@link Kind#SWITCH}：界面归属；界面 key 无法解析时为 {@code null}
     */
    public record Screen(String flowKey, Kind kind, String uiKey, DeviceRole owner) {

        public boolean isSwitch() {
            return kind == Kind.SWITCH;
        }

        /** 需要"重推一次视图"吗——{@link Kind#SWITCH} 与 {@link Kind#REUSE} 都要，{@link Kind#NONE} 不要。 */
        public boolean touchesScreen() {
            return kind != Kind.NONE;
        }
    }

    private final String businessId;
    private final Map<String, Screen> screens;

    private ScreenPlan(String businessId, Map<String, Screen> screens) {
        this.businessId = businessId;
        this.screens = Map.copyOf(screens);
    }

    /**
     * 编译全部环节的屏幕声明。
     *
     * <p>返回的问题只有一类：步骤里的 {@code ui.show} 指向了不存在的界面。
     * 它是"引用可解析"的一种，但**只有走过 {@code ui.show} 的地方才看得见**，
     * 所以在这里报出来；汇总成机器可读形状（位置 + 期望 + 实际 + 怎么改）由共享的
     * {@link ConfigProblem} 承担，避免另起一处重新解析一遍引用。</p>
     */
    public static Result compile(BusinessDefinition definition) {
        Map<String, Screen> screens = new LinkedHashMap<>();
        List<ConfigProblem> problems = new ArrayList<>();

        for (int index = 0; index < definition.flows().size(); index++) {
            Flow flow = definition.flows().get(index);
            String location = "flows[" + index + "]";
            List<FlowStep> shows = UiCatalog.uiShowSteps(flow);

            String declaredUi = declaredUi(flow, shows);
            if (declaredUi == null) {
                // 有设备侧步骤却没有任何屏幕声明 → 沿用当前；纯平台环节 → 不动屏幕
                Kind kind = flow.isPlatformOnly() ? Kind.NONE : Kind.REUSE;
                screens.put(flow.key(), new Screen(flow.key(), kind, null, null));
                continue;
            }

            Optional<UiResource> resource = definition.ui(declaredUi);
            if (resource.isEmpty()) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.UI_SHOW_UNKNOWN, location + ".ui",
                        "一个已声明的界面 key（可选：" + definition.uiOwners().keySet() + "）", declaredUi,
                        "改成已声明的界面 key，或先在 uis[] 里建这个界面"));
                // 仍然登记为 SWITCH 并如实留下 null owner：**不降级成 REUSE**。
                // 降级会把"这里配错了"变成"这里打算沿用当前"，排障时会去错的地方找。
                screens.put(flow.key(), new Screen(flow.key(), Kind.SWITCH, declaredUi, null));
                continue;
            }
            screens.put(flow.key(), new Screen(flow.key(), Kind.SWITCH, declaredUi, resource.get().owner()));
        }

        return new Result(new ScreenPlan(definition.id(), screens), problems);
    }

    /**
     * 这个环节在**入口**要显示的界面。
     *
     * <p>优先取设备触发器挂着的界面：它是"长在界面上的规则"的另一半——R11 已裁决规则与 UI 成对切换、
     * 按键语义天然按 UI 区分，因此"按哪个键"本身就说明了屏幕在哪。步骤里的 {@code ui.show}
     * 只在这个环节没有设备触发器（外部触发、初始化环节）时才是入口屏幕。</p>
     */
    private static String declaredUi(Flow flow, List<FlowStep> shows) {
        if (flow.entry() != null && flow.entry().isDevice()
                && flow.entry().ui() != null && !flow.entry().ui().isBlank()) {
            return flow.entry().ui().trim();
        }
        for (FlowStep step : shows) {
            if (step.ui() != null && !step.ui().isBlank()) {
                return step.ui().trim();
            }
        }
        return null;
    }

    public record Result(ScreenPlan plan, List<ConfigProblem> problems) {

        public boolean ok() {
            return problems.isEmpty();
        }

        public List<String> messages() {
            return problems.stream().map(ConfigProblem::toString).toList();
        }
    }

    public String businessId() {
        return businessId;
    }

    public Map<String, Screen> screens() {
        return screens;
    }

    public Optional<Screen> of(String flowKey) {
        return flowKey == null ? Optional.empty() : Optional.ofNullable(screens.get(flowKey));
    }

    /** 入口屏幕是某个界面的环节 —— 反向索引，视图下发时按界面找环节用。 */
    public List<Screen> switchingTo(String uiKey) {
        if (uiKey == null) {
            return List.of();
        }
        String normalized = uiKey.trim();
        return screens.values().stream()
                .filter(screen -> screen.isSwitch() && normalized.equals(screen.uiKey()))
                .toList();
    }
}
