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
     */
    record Frozen(String deploymentId,
                  String businessId,
                  String localDeviceId,
                  List<String> targetDeviceIds,
                  List<String> triggers,
                  String initializationFlowKey,
                  String credential) implements FreezeOutcome {
        public Frozen {
            targetDeviceIds = targetDeviceIds == null ? List.of() : List.copyOf(targetDeviceIds);
            triggers = triggers == null ? List.of() : List.copyOf(triggers);
        }
    }

    record Rejected(String code, String message, List<String> details) implements FreezeOutcome {
    }

    /** Stable machine-readable freeze rejection codes, independent of HTTP representation. */
    final class Codes {
        public static final String LOCAL_DEVICE_REQUIRED = "local_device_required";
        public static final String UNKNOWN_BUSINESS = "unknown_business";
        public static final String EDIT_CONFLICT = "edit_conflict";
        public static final String CONFIG_INVALID = "config_invalid";
        public static final String TRIGGER_CATALOG_INVALID = "trigger_catalog_invalid";
        public static final String TARGET_DEVICE_REQUIRED = "target_device_required";
        public static final String TARGET_DEVICE_UNEXPECTED = "target_device_unexpected";
        public static final String DEVICE_ROLES_MUST_BE_DISTINCT = "device_roles_must_be_distinct";
        public static final String DEVICE_NOT_OWNED = "device_not_owned";
        public static final String COMPILE_FAILED = "compile_failed";

        private Codes() {
        }
    }

    static FreezeOutcome rejected(String code, String message, List<String> details) {
        return new Rejected(code, message, details == null ? List.of() : details);
    }
}
