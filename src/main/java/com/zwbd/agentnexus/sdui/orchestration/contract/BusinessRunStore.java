package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 执行记录的存放处（R9 落库清单的第 4 项，也是 R18 的"只维护一张简单的执行记录表"）。
 *
 * <h2>这张表要回答的唯一问题</h2>
 * <p>"刚才那一下为什么没反应"——即 <b>谁、在哪台设备、进了哪个环节、成功还是失败、停在哪一步、什么时候</b>。
 * R18 明确"不做回放与调试记录"，所以步骤明细压成一格 JSON（{@link Run#stepSummaries}），
 * 不另建步骤表：建表就会引诱人去写回放，而"停在第几步"一格 JSON 就能回答。</p>
 * <p>运行记录另有仅供活动续接使用的临时字段：录音挂起位置，或等待外部触发首个报告时的输入值。
 * 这些字段不进入 {@link Run} 查询结果；报告认领、终态完成或等待超时后立即清除，不构成历史回放。</p>
 *
 * <h2>为什么"开始"与"结束"是两个方法而不是一个"写完再存"</h2>
 * <p>因为**失败发生在中间**。一次交互可能在第三步失败、也可能平台在第五步被重启。
 * 若只在结束时落库，那么"平台重启后这次交互怎么了"永远没有答案，而这正是排障最常见的问题。
 * 先落一条 {@code running}，再在结束时补终态，中断的那次于是留下一条看得见的、没有 {@code completedAt}
 * 的记录——它本身就是一个结论。</p>
 *
 * <h2>实现方必须注意</h2>
 * <p>两张表的键都是 {@code deviceId}，而<b>写入发生在设备消息线程上</b>，那个线程没有租户。
 * 实现必须自己建立设备归属租户（见 {@link DeviceTenantScope}），否则会写进错误的租户、
 * 之后按设备查又查不到——这是 M0 对拍里 D2 的形态。</p>
 */
public interface BusinessRunStore {

    String STATUS_RUNNING = "running";
    String STATUS_PASSED = "passed";
    String STATUS_FAILED = "failed";

    /**
     * 一条执行记录。
     *
     * @param stoppedAtIndex 停在第几步（下标）；跑完为空。R27：任一步失败即中止，所以失败必有值
     * @param stepSummaries  有序步骤执行摘要
     */
    record Run(String id,
               String businessId,
               String deploymentId,
               String deviceId,
               String flowKey,
               String triggerSource,
               String invocationId,
               String status,
               Integer stoppedAtIndex,
               String stoppedAtAction,
               String error,
               List<StepSummary> stepSummaries,
               LocalDateTime startedAt,
               LocalDateTime completedAt) {

        /** 已经跑到终态（无论成功失败）。{@code false} 意味着这次交互没跑完——多半是平台重启截断的。 */
        public boolean isTerminal() {
            return completedAt != null;
        }

        public boolean isPassed() {
            return STATUS_PASSED.equals(status);
        }
    }

    record SuspendedContinuation(Run run, String kind, int position, long createdAtMillis,
                                 Map<String, Object> values) { }

    /**
     * 落一条 {@code running} 记录，表示"这次交互开始了"。
     *
     * @param triggerSource 设备交互点（{@code button.pwr.long_press}）、外部方法名（{@code say}），
     *                      或显式初始化触发（{@code initialization}）
     */
    Run begin(String businessId,
              String deploymentId,
              String deviceId,
              String flowKey,
              String triggerSource,
              String invocationId);

    Optional<Run> find(String runId);

    /**
     * 按**调用标识**找这次交互的记录 —— 幂等去重的唯一落点。
     *
     * <p>{@code invocationId} 由平台从"部署 + 设备 + 触发来源 + 调用方给的幂等键"确定性派生
     * （见 {@code TriggerInvocation}），因此同一个幂等键重复投递会算出同一个值，查得到就是重复。</p>
     *
     * <p><b>为什么不另立一张幂等表</b>：R18 明确"只维护一张简单的执行记录表"。
     * 而"这次交互是不是已经开始了"恰恰是执行记录表里已经写下的事实——再建一张表，
     * 就会出现"幂等表说没来过、执行记录里有一条"这种两个真值不一致的状态，
     * 而它只会在并发或部分失败时出现，最难复现。</p>
     *
     * <p>{@code deviceId} 同样必填，理由与 {@link #complete} 一致：它是租户的来源。</p>
     */
    Optional<Run> findByInvocationId(String deviceId, String invocationId);

    /** Persisted platform continuation awaiting a later toggle/report for the same device flow. */
    Optional<SuspendedContinuation> findSuspendedContinuation(String deviceId, String deploymentId, String flowKey);

    List<SuspendedContinuation> findSuspendedContinuationsOfDevice(String deviceId);

    List<SuspendedContinuation> findExternalReportWaitsOfDevice(String deviceId);

    /** Running records without a saved continuation were interrupted before suspension. */
    List<Run> findInterruptedRunsOfDevice(String deviceId);

    /** Complete this operation successfully while atomically retaining its recording session continuation. */
    void suspend(String runId, String deviceId, int position, long createdAtMillis,
                 List<StepSummary> stepSummaries);

    void awaitExternalReport(String runId, String deviceId, long createdAtMillis,
                             Map<String, Object> values);

    void clearContinuation(String runId, String deviceId);

    int expireExternalReportWaitsBefore(long cutoffMillis, int limit);

    /**
     * 补终态。
     *
     * <p>{@code deviceId} 是**必填**的，看起来与 {@code runId} 冗余，但它是租户的来源：
     * 记录是租户表，而"读出来才知道是哪台设备"是行不通的——读本身就需要先知道租户。
     * 把设备号放在入参里，实现才能在读取之前建立归属租户。少了它，从设备线程补终态时会查不到
     * 自己刚写下的那行，而记录会永远停在 {@code running}。</p>
     *
     * @param status       {@link #STATUS_PASSED} 或 {@link #STATUS_FAILED}；不允许写 {@code running}
     * @param stoppedAtIndex 失败时必填（R27：失败即中止，所以一定停在某一步）
     */
    void complete(String runId,
                  String deviceId,
                  String status,
                  Integer stoppedAtIndex,
                  String stoppedAtAction,
                  String error,
                  List<StepSummary> stepSummaries);

    /** 某设备最近的执行记录，按开始时间倒序。 */
    List<Run> recentOfDevice(String deviceId, int limit);

    List<Run> recentOfDeployment(String deploymentId, int limit);

    record RunPage(List<Run> items, int page, int size, long totalElements) { }

    RunPage pageOfDeployment(String deploymentId, int page, int size);

    /**
     * 按时间清理（R19）。**只删已到终态的行**：把还在 {@code running} 的行删掉，
     * 会让一次被中断的交互失去唯一的痕迹，而那正是排障时最需要的一条。
     *
     * <p>删除范围是**当前租户**（本表带 {@code @TenantId}）。调用方需在目标租户下调用——
     * M9 的清理任务按租户逐个调用，而不是指望一次全库删除：全库删除要先绕过租户过滤，
     * 那等于给这条路径开一个无租户的口子。</p>
     *
     * @return 实际删除的行数
     */
    int purgeCompletedBefore(LocalDateTime cutoff);

    /**
     * 全租户执行定期保留策略：只物理删除截止时间之前已完成的记录，不读取或返回任何租户数据。
     * 该维护操作由平台保留清理任务调用；业务查询仍必须使用上面的租户范围方法。
     */
    int purgeAllCompletedBefore(LocalDateTime cutoff);
}
