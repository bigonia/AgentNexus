package com.zwbd.agentnexus.sdui.orchestration.trigger;

import java.util.List;

/**
 * 冻结一次业务定义的结果。
 *
 * <p>与 {@link TriggerOutcome} 分开：那个描述"一次外部调用"，这个描述"一次冻结动作"。
 * 两者的拒绝原因没有交集（这里是"定义编不出来 / 槽位没绑对"，那里是"凭据和值不对"），
 * 合成一个类型只会让调用方多一层无意义的判断。</p>
 */
public sealed interface FreezeOutcome permits FreezeOutcome.Frozen, FreezeOutcome.Rejected {

    /**
     * 冻结成功。
     *
     * @param credential 对外凭据；业务没有外部触发器时为 {@code null}（**不签发用不上的凭据**：
     *                   发一个没有对应触发器的凭据，等于给出一把开不了任何门的钥匙，
     *                   而它还会出现在导出给使用方的凭证清单里）
     * @param initialRunId 首个环节的激活记录；业务没有首个环节时为 {@code null}
     * @param initialRunDuplicate 是否复用了已有的一次激活
     */
    record Frozen(String deploymentId,
                  String businessId,
                  int businessVersion,
                  String localDeviceId,
                  String targetDeviceId,
                  List<String> triggers,
                  String initialFlowKey,
                  String credential,
                  String initialRunId,
                  boolean initialRunDuplicate) implements FreezeOutcome {
    }

    record Rejected(String code, String message, List<String> details) implements FreezeOutcome {
    }

    static FreezeOutcome rejected(String code, String message, List<String> details) {
        return new Rejected(code, message, details == null ? List.of() : details);
    }
}
