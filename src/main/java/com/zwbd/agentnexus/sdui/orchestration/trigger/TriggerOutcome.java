package com.zwbd.agentnexus.sdui.orchestration.trigger;

import java.time.LocalDateTime;
import java.util.List;
import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;

/**
 * 一次外部触发器调用的结果。
 *
 * <p>用 {@code sealed} 而不是"返回对象 + 抛异常"：拒绝的**种类**是接口契约的一部分，
 * 调用方要能按种类分支（拿错凭据要重新取，值写错要改请求，设备没装业务要去部署），
 * 而这些分支必须能被穷举——漏掉一种就会被编译器指出来。</p>
 */
public sealed interface TriggerOutcome permits TriggerOutcome.Accepted, TriggerOutcome.Rejected {

    /** 调用已被受理：这次交互已经登记，值已交给环节。 */
    record Accepted(Invocation invocation) implements TriggerOutcome {
    }

    /**
     * 调用被拒绝。
     *
     * @param code   机器可读的错误码，见 {@link Codes}
     * @param status 建议的 HTTP 状态码——**由服务层决定而不是控制层猜**，
     *               因为"这个错误是找不到还是没权限"只有服务层知道
     * @param details 明细（值校验的逐项问题等）；无明细时为空列表
     */
    record Rejected(String code, int status, String message, List<String> details) implements TriggerOutcome {
    }

    /**
     * 一次已受理的交互。
     *
     * @param duplicate 是否因为幂等键命中而**复用了**已有的一次调用（此时不会再产生第二条执行记录）
     */
    record Invocation(String invocationId,
                      String runId,
                      String businessId,
                      String deploymentId,
                                            String deviceId,
                      String flowKey,
                      String triggerSource,
                      String idempotencyKey,
                      boolean duplicate,
                      LocalDateTime startedAt,
                      String status,
                      boolean terminal,
                      Integer stoppedAtIndex,
                      String stoppedAtAction,
                      String error,
                      List<StepSummary> stepSummaries) {
        public Invocation {
            stepSummaries = stepSummaries == null ? List.of() : List.copyOf(stepSummaries);
        }
    }

    /** 错误码。取值刻意与 HTTP 语义解耦：这里是业务结论，状态码只是它的一个投影。 */
    final class Codes {

        /** 凭据不存在、已撤销，或方向不对（终端 token 被拿来当对外凭据用）。 */
        public static final String UNKNOWN_CREDENTIAL = "unknown_credential";

        /** 路径上的业务与凭据所属的部署不是同一个。 */
        public static final String BUSINESS_MISMATCH = "business_mismatch";

        /** 调用的租户里查不到这份部署：业务没装、已卸下，或不属于调用方。 */
        public static final String NO_ACTIVE_DEPLOYMENT = "no_active_deployment";

        /** 凭据所属设备不在这份部署的绑定里。 */
        public static final String SCOPE_MISMATCH = "scope_mismatch";

        /** 部署记录里没有这台设备的冻结计划（部署时未覆盖到它）。 */
        public static final String NO_FROZEN_PLAN = "no_frozen_plan";

        /** 设备尚未确认安装此实例，或实例已进入卸载流程。 */
        public static final String INSTANCE_NOT_APPLIED = "instance_not_applied";

        /** A previous invocation for this flow still owns a suspended toggle continuation. */
        public static final String INVOCATION_SUSPENDED = "invocation_suspended";

        /** 计划格式已被当前运行时移除，需要重新冻结和部署。 */
        public static final String UNSUPPORTED_PLAN_VERSION = "unsupported_plan_version";

        /** 冻结计划与当前版本匹配但内部结构损坏。 */
        public static final String INVALID_FROZEN_PLAN = "invalid_frozen_plan";

        /** 这个业务里没有叫这个名字的外部触发器。 */
        public static final String UNKNOWN_TRIGGER = "unknown_trigger";

        /** 入参不符触发器声明的值（缺失、类型不符、或给了没声明的值）。 */
        public static final String INVALID_VALUES = "invalid_values";

        private Codes() {
        }
    }
}
