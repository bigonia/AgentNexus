package com.zwbd.agentnexus.sdui.orchestration.compile;

import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一个环节步骤的编译结果：要么下沉为终端本地响应动作，要么留在平台（附"为什么"）。
 *
 * <p>它是 {@link FlowStep} 的**编译产物**，不是替身——{@code FlowStep} 是用户配置形态
 * （动作 + 参数 + 产出），本类补齐了"这台设备上这一步该不该下发"的判定与理由。
 * 两者分开的理由与 {@code TriggerEntry} 之于 {@code FlowEntry} 相同：部署即冻结（D3），
 * 运行时读的是部署那一刻固化的这份判定，而不是回读当前定义重新判定。</p>
 *
 * @param kind       下沉 / 平台 / 拒绝
 * @param step       原始步骤，定位与"怎么改"的依据
 * @param flowKey    所属环节，冻结计划里自包含的定位信息
 * @param stepIndex  步骤在环节内的下标
 * @param action     下沉时的终端动作名；其余形态为 {@code null}
 * @param params     下沉时的动作参数（已求值为字面量）；其余形态为空表
 * @param reason     平台 / 拒绝形态下"为什么不能下沉"，人可读
 */
public record CompileStep(Kind kind,
                          FlowStep step,
                          String flowKey,
                          int stepIndex,
                          String action,
                          Map<String, Object> params,
                          String reason) {

    /** 编译结果的三种形态。 */
    public enum Kind {
        /** 下沉为终端本地响应动作。 */
        SINK,
        /** 留给平台（截断或跨设备）：运行时在收到交互上报后执行。 */
        PLATFORM,
        /** 配置本身说不清 / 动作根本不可下沉，编译期显式拒绝（R5）。 */
        REJECT
    }

    public CompileStep {
        params = params == null ? Map.of() : Map.copyOf(new LinkedHashMap<>(params));
    }

    public static CompileStep sink(FlowStep step, String flowKey, int stepIndex,
                                   String action, Map<String, Object> params) {
        return new CompileStep(Kind.SINK, step, flowKey, stepIndex, action, params, null);
    }

    public static CompileStep platform(FlowStep step, String flowKey, int stepIndex, String reason) {
        return new CompileStep(Kind.PLATFORM, step, flowKey, stepIndex, null, Map.of(), reason);
    }

    public static CompileStep reject(FlowStep step, String flowKey, int stepIndex, String reason) {
        return new CompileStep(Kind.REJECT, step, flowKey, stepIndex, null, Map.of(), reason);
    }

    public boolean isSink() {
        return kind == Kind.SINK;
    }

    public boolean isPlatform() {
        return kind == Kind.PLATFORM;
    }

    public boolean isReject() {
        return kind == Kind.REJECT;
    }

    /** 目标槽位；平台步骤为 {@code null}。 */
    public DeviceRole target() {
        return step == null ? null : step.target();
    }

    /** 可读的定位，进错误信息与日志。 */
    public String location() {
        return "flows[" + flowKey + "].steps[" + stepIndex + "]";
    }
}
