package com.zwbd.agentnexus.sdui.orchestration.model;

import java.util.List;

/**
 * 配置门禁：**"这份定义现在能不能被下发"** 的最小接口。
 *
 * <h2>为什么需要这个接口，而不是让冻结流程直接依赖校验器</h2>
 * <p>校验器（{@code BusinessConfigChecker}）本身就依赖 {@code TriggerCatalog} 与
 * {@code UiCatalog}（它要把三处目录的结论汇总成同一种形状）。若冻结流程再反过来直接依赖校验器，
 * {@code trigger} 与 {@code validate} 两个包就互相依赖了。声明放在 {@code model}——谁都不依赖的
 * 共同词汇层——依赖方向就只剩一条：{@code validate} → {@code model} ← {@code trigger}。</p>
 *
 * <h2>为什么返回值是"拦住的问题"而不是布尔</h2>
 * <p>"不能下发"这个结论对用户毫无用处；他需要的是<strong>哪一格、期望什么、实际是什么、怎么改</strong>。
 * 因此门禁返回的是问题清单，调用方直接把它交给用户。</p>
 *
 * <p>只返回 {@link ConfigProblem.Severity#ERROR}：WARNING（孤儿界面之类）不拦任何东西——
 * 把提醒当成门禁会让"能部署"变成一个需要解释的问题。</p>
 */
public interface ConfigGate {

    /** 一份定义里会阻止下发的全部问题；为空表示可以下发。 */
    List<ConfigProblem> blockers(BusinessDefinition definition);
}
