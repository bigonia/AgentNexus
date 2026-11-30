package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.plan.PlanStep;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import com.zwbd.agentnexus.sdui.orchestration.plan.SceneIdentity;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenPort;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership.Ownership;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceDeploymentSelection;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.orchestration.contract.FlowInteraction;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerInvocation;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * M6 运行时：把一次交互上报（{@code platform.interaction}）续接成"平台接着跑完留在平台的步骤"。
 *
 * <h2>运行时边界</h2>
 * <p>本类面向环节模型
 * （{@code deploymentId + flowKey}），从部署记录的冻结计划（{@code ScenePlanCodec} 固化的
 * {@code platformSteps}）里取步骤。两者回答同一个问题——"终端本地跑完、交回平台后，平台接着做什么"——
 * 输入是环节 + 有序步骤列表。</p>
 *
 * <h2>上下文怎么恢复（M6.1）</h2>
 * <p>终端只上报 {@code device_id + token}。上报 token 在签发时持久化
 * {@code deploymentId + flowKey}，因此这里能定位到"哪次部署的哪个环节"，再读部署记录的冻结计划取平台步骤。
 * 不根据设备当前活动部署推测历史交互所属版本。</p>
 *
 * <h2>值作用域（M6.2）</h2>
 * <p>一次交互 = 一个 {@link InvocationScope}。步骤的 {@code with} 里 {@code @引用} 去作用域取值，
 * 步骤的 {@code produces} 把产出写回作用域，供后续步骤引用。续接**算同一次业务流程**（业务模型 §5.2），
 * 因此作用域跨续接保留。</p>
 *
 * <h2>失败语义（M6.3）</h2>
 * <p>任一步失败即中止，不重试、不回滚（R27），并落 {@code stoppedAtIndex} + {@code stoppedAtAction}
 * + {@code error} 到执行记录。</p>
 *
 * <p>{@code ui.show} 只更新显示和可用绑定，不执行页面上的设备触发器。
 * 同一次交互可以更新入口页面或重复显示页面；后续按键是新的交互。</p>
 */
@Slf4j
@Service
public class FlowRuntimeService {



    /** Debug replacement terminates suspended capture runs without executing their success continuation. */
    public void interruptDebugCapture(String deviceId) {
        log.info("调试操作替换旧采集并结束关联业务: device={}", deviceId);
        executor.markDebugCaptureStopped(deviceId);
        cancelCaptures(deviceId, "采集被调试操作中断");
    }

    private final FlowRuntimePorts.RecordedAudio uplinkAudio;
    private final ScreenOwnership screenOwnership;
    private final InteractionTokenPort tokenService;
    private final BusinessDeploymentStore deployments;
    private final BusinessRunStore runs;
    private final PlatformStepExecutor executor;
    private final ExternalInvocationRegistry externalInvocations;
    private final PrimaryViewPublisher primaryViews;
    private final FlowRuntimePorts.DeviceWork deviceWork;

    public FlowRuntimeService(FlowRuntimePorts.RecordedAudio uplinkAudio,
                              InteractionTokenPort tokenService,
                              BusinessDeploymentStore deployments,
                              BusinessRunStore runs,
                              PlatformStepExecutor executor,
                              ScreenOwnership screenOwnership,
                              ExternalInvocationRegistry externalInvocations,
                              PrimaryViewPublisher primaryViews,
                              FlowRuntimePorts.DeviceWork deviceWork) {
        this.uplinkAudio = uplinkAudio;
        this.screenOwnership = screenOwnership;
        this.tokenService = tokenService;
        this.deployments = deployments;
        this.runs = runs;
        this.executor = executor;
        this.externalInvocations = externalInvocations;
        this.primaryViews = primaryViews;
        this.deviceWork = deviceWork;
    }

    private final BusinessResourceStore sharedResources = new BusinessResourceStore(
            java.nio.file.Path.of(System.getProperty("agentnexus.resources.path", "upload-dir/business-resources")));

    private record PendingCapture(FlowContext context, InvocationScope scope, int position,
                                  List<StepSummary> summaries, long createdAtMillis) { }
    private final java.util.concurrent.ConcurrentMap<String, PendingCapture> pendingCaptures =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile boolean applicationClosing;

    @Value("${sdui.audio.recording-continuation-max-age-ms:1800000}")
    private long recordingContinuationMaxAgeMs = 1_800_000L;

    private static String captureKey(FlowContext context) {
        return context.deviceId() + ":" + context.deployment().id() + ":" + context.flowKey();
    }

    @EventListener
    public void onDisconnect(com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent event) {
        if (applicationClosing) {
            preserveCapturesForRestart(event.deviceId());
            return;
        }
        cancelCaptures(event.deviceId(), "设备断开，采集环节已结束");
    }

    @EventListener
    public void onApplicationClosing(ContextClosedEvent event) {
        applicationClosing = true;
    }

    private void preserveCapturesForRestart(String deviceId) {
        pendingCaptures.forEach((key, pending) -> {
            if (!deviceId.equals(pending.context().deviceId())) return;
            if (!pendingCaptures.remove(key, pending)) return;
            pending.scope().clear();
            externalInvocations.find(deviceId, pending.context().deployment().id(), pending.context().flowKey())
                    .filter(invocation -> invocation.invocationId().equals(pending.context().invocationId()))
                    .ifPresent(externalInvocations::abandonForRestart);
            log.info("平台正常关闭，保留已持久化的录音续接供重启恢复: device={}, deployment={}, flow={}, run={}",
                    deviceId, pending.context().deployment().id(), pending.context().flowKey(),
                    pending.context().runId());
        });
    }

    @EventListener
    public void onDeviceRuntimeReady(com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent event) {
        if (event == null || event.deviceId() == null) return;
        for (BusinessRunStore.Run interrupted : runs.findInterruptedRunsOfDevice(event.deviceId())) {
            failInterruptedRun(interrupted);
        }
        List<BusinessRunStore.SuspendedContinuation> suspended = runs
                .findSuspendedContinuationsOfDevice(event.deviceId()).stream()
                .sorted(java.util.Comparator.comparingLong(BusinessRunStore.SuspendedContinuation::createdAtMillis))
                .toList();
        for (BusinessRunStore.SuspendedContinuation continuation : suspended) {
            try {
                BusinessRunStore.Run run = continuation.run();
                if (!event.deploymentsRecovered()) {
                    failUnavailableContinuation(continuation, event.deviceId());
                    continue;
                }
                Optional<DeploymentSnapshot> deployment = deployments.find(run.deploymentId())
                        .filter(DeploymentSnapshot::isActive)
                        .filter(value -> DeviceDeploymentSelection.hasAppliedConfig(value, event.deviceId()));
                if (deployment.isEmpty()) {
                    failUnavailableContinuation(continuation, event.deviceId());
                    continue;
                }
                var trigger = deployment.get().planOf(event.deviceId()).stream()
                        .flatMap(plan -> plan.triggers().entries().stream())
                        .filter(entry -> run.flowKey().equals(entry.flowKey())).findFirst().orElse(null);
                String triggerId = trigger == null ? run.triggerSource()
                        : trigger.isExternal() ? "platform.trigger" : trigger.interaction();
                InteractionTokenPort.TokenContext token = new InteractionTokenPort.TokenContext(
                        event.deviceId(), triggerId, deployment.get().id(), run.flowKey());
                restoreSuspendedContinuation(continuation, deployment.get(), token);
            } catch (RuntimeException failure) {
                log.error("设备 ready 后恢复挂起录音续接失败，设备初始化继续: device={}, run={}",
                        event.deviceId(), continuation.run().id(), failure);
            }
        }
    }

    private void failInterruptedRun(BusinessRunStore.Run run) {
        String error = "平台重启时该交互尚未进入可恢复的挂起点，执行已中止";
        List<StepSummary> summaries = new java.util.ArrayList<>(run.stepSummaries());
        summaries.add(new StepSummary(0, "platform.restart", run.deviceId(), "failed",
                Map.of("interrupted", true), error));
        runs.complete(run.id(), run.deviceId(), BusinessRunStore.STATUS_FAILED,
                0, "platform.restart", error, summaries);
        log.warn("平台重启后终结未持久化续接点的运行记录: device={}, deployment={}, flow={}, run={}",
                run.deviceId(), run.deploymentId(), run.flowKey(), run.id());
    }

    private void failUnavailableContinuation(BusinessRunStore.SuspendedContinuation continuation, String deviceId) {
        BusinessRunStore.Run run = continuation.run();
        StepSummary recording = run.stepSummaries().stream()
                .filter(summary -> "audio.record".equals(summary.action())
                        && Boolean.TRUE.equals(summary.detail().get("awaitingStop")))
                .reduce((previous, latest) -> latest).orElse(null);
        String target = recording == null || recording.target() == null ? deviceId : recording.target();
        String captureId = recording != null && recording.detail().get("captureId") instanceof String value
                ? value : null;
        executor.abandonExpiredRecording(target, run.invocationId(), captureId);
        List<StepSummary> summaries = new java.util.ArrayList<>(run.stepSummaries());
        int index = recording == null ? continuation.position() : recording.index();
        String error = "设备重连后原部署已不再生效，挂起录音流程已结束";
        summaries.add(new StepSummary(index, "audio.record", target, "failed",
                Map.of("continuationUnavailable", true), error));
        runs.complete(run.id(), deviceId, BusinessRunStore.STATUS_FAILED,
                index, "audio.record", error, summaries);
        log.warn("设备重连后发现挂起流程所属部署已失效，已结束: device={}, deployment={}, flow={}, run={}",
                deviceId, run.deploymentId(), run.flowKey(), run.id());
    }

    @EventListener
    public void onBusinessCleared(com.zwbd.agentnexus.sdui.v2.business.BusinessClearedEvent event) {
        cancelCaptures(event.deviceId(), "业务已清理，采集环节已结束");
    }

    @EventListener
    public void onBusinessInstanceRemoved(
            com.zwbd.agentnexus.sdui.v2.business.BusinessInstanceRemovedEvent event) {
        pendingCaptures.forEach((key, pending) -> {
            if (!event.deviceId().equals(pending.context().deviceId())
                    || !event.deploymentId().equals(pending.context().deployment().id())) return;
            cancelCapture(key, pending, "部署实例已卸载，采集环节已结束");
        });
    }

    private void cancelCaptures(String deviceId, String error) {
        pendingCaptures.forEach((key, pending) -> {
            boolean involved = deviceId.equals(pending.context().deviceId()) || pending.summaries().stream()
                    .anyMatch(summary -> "audio.record".equals(summary.action()) && deviceId.equals(summary.target()));
            if (involved) cancelCapture(key, pending, error);
        });
    }

    private void cancelCapture(String key, PendingCapture pending, String error) {
        if (!pendingCaptures.remove(key, pending)) return;
        pending.summaries().stream().filter(summary -> "audio.record".equals(summary.action()))
                .map(StepSummary::target).filter(java.util.Objects::nonNull).distinct()
                .forEach(target -> executor.cancelRecording(target, pending.scope().invocationId()));
        pending.scope().clear();
        runs.complete(pending.context().runId(), pending.context().deviceId(), BusinessRunStore.STATUS_FAILED,
                pending.summaries().stream().filter(summary -> "audio.record".equals(summary.action()))
                        .reduce((previous, latest) -> latest).map(StepSummary::index).orElse(pending.position()),
                "audio.record", error, pending.summaries());
        FlowContext context = pending.context();
        if (context.token() != null && "platform.trigger".equals(context.token().triggerId())) {
            externalInvocations.find(context.deviceId(), context.deployment().id(), context.flowKey())
                    .filter(invocation -> invocation.invocationId().equals(context.invocationId()))
                    .ifPresent(externalInvocations::complete);
        }
    }

    // ── 交互上报驱动 ────────────────────────────────────────────────────────

    /**
     * 处理终端的业务交互上报。
     *
     * <p>只在平台自己签发、方向为 {@code REPORT} 的上报 token 上响应；非环节模型的上下文不会
     * 被解释为有效调用。</p>
     */
    @EventListener
    public void onInteraction(FlowInteraction interaction) {
        if (interaction == null || interaction.deviceId() == null || interaction.token() == null) {
            return;
        }
        Optional<FlowContext> resolved = resolveReport(interaction.deviceId(), interaction.token());
        if (resolved.isEmpty()) {
            log.debug("业务上报不属于环节模型场景，无需续接: device={}, token={}",
                    interaction.deviceId(), mask(interaction.token()));
            return;
        }
        FlowContext ctx = resolved.get();
        // The external-trigger adapter already advanced this device's generation before
        // dispatching platform.trigger. Its report is the expected continuation, not a new
        // interaction that should cancel the trigger's own temporary-view lifecycle.
        if (ctx.token() == null || !"platform.trigger".equals(ctx.token().triggerId())) {
        }
        if (ctx.token() != null && LocalExecutionMonitor.isMonitoring(ctx.token().triggerId())) {
            if (ctx.token().triggerId().endsWith("#local-done") && ctx.deployment().planOf(ctx.deviceId())
                    .map(plan -> platformStepsFor(plan, ctx.flowKey()).isEmpty()).orElse(false)) finishInteraction(ctx);
            return;
        }
        FlowOutcome outcome = continueFlow(ctx);
        if (!BusinessRunStore.STATUS_RUNNING.equals(outcome.status())) {
            finishInteraction(outcome.context() == null ? ctx : outcome.context());
        }
    }

    /** Restores the primary view when a physical entry fails before its execution report. */
    public void finishFailedEntry(String deviceId, DeploymentSnapshot deployment, String flowKey) {
        finishInteraction(new FlowContext(deviceId, deployment, flowKey, null, Map.of(), null, null));
    }

    private void finishInteraction(FlowContext completedContext) {
        if (completedContext.invocationId() == null || completedContext.token() == null
                || !"platform.trigger".equals(completedContext.token().triggerId())) return;
        externalInvocations.find(completedContext.deviceId(), completedContext.deployment().id(),
                        completedContext.flowKey())
                .filter(pending -> pending.runId().equals(completedContext.runId()))
                .ifPresent(externalInvocations::complete);
    }


    /** Releases external work after a forced stop and reaps stale suspended recording contexts. */
    @Scheduled(fixedDelayString = "${sdui.audio.toggle-recording-timeout-scan-ms:1000}")
    public void releaseExternalQueueAfterRecordingTimeout() {
        pendingCaptures.forEach((key, capture) -> {
            FlowContext context = capture.context();
            String invocationId = capture.scope().invocationId();
            long stoppedAt = 0L;
            boolean awaitingArtifact = false;
            for (StepSummary summary : capture.summaries()) {
                if (!"audio.record".equals(summary.action())) continue;
                String target = summary.target() == null ? context.deviceId() : summary.target();
                stoppedAt = Math.max(stoppedAt, executor.toggleRecordingStoppedAt(target, invocationId));
                awaitingArtifact |= Boolean.TRUE.equals(summary.detail().get("awaitingArtifact"));
            }
            if (stoppedAt > 0) {
                boolean timeoutStopped = capture.summaries().stream()
                        .filter(summary -> "audio.record".equals(summary.action()))
                        .map(summary -> summary.target() == null ? context.deviceId() : summary.target())
                        .anyMatch(deviceId -> executor.isToggleRecordingTimeoutStopped(deviceId, invocationId));
                boolean timeoutAlreadyPersisted = capture.summaries().stream()
                        .anyMatch(summary -> Boolean.TRUE.equals(summary.detail().get("timeoutStopped")));
                if (timeoutStopped && !timeoutAlreadyPersisted) {
                    boolean queued = deviceWork.execute(context.deviceId(), "audio.record.timeout.persist", () -> {
                        if (pendingCaptures.get(key) != capture) return;
                        PendingCapture stopped = withTimeoutStop(capture, context.deviceId(), invocationId);
                        runs.suspend(context.runId(), context.deviceId(), stopped.position(), stopped.createdAtMillis(),
                                stopped.summaries());
                        if (!pendingCaptures.replace(key, capture, stopped)) return;
                        if (context.token() != null && "platform.trigger".equals(context.token().triggerId())) {
                            externalInvocations.find(context.deviceId(), context.deployment().id(), context.flowKey())
                                    .filter(pending -> pending.invocationId().equals(context.invocationId()))
                                    .filter(externalInvocations::suspendAfterRecordingTimeout)
                                    .ifPresent(pending -> {
                                        log.info("录音超时停止已确认，释放设备外部触发队列；原环节保留待续接: device={}, deployment={}, flow={}, run={}",
                                                context.deviceId(), context.deployment().id(), context.flowKey(), context.runId());
                                    });
                        }
                    });
                    if (!queued) log.warn("录音超时状态未能进入设备串行队列: device={}",
                            context.deviceId());
                }
            }

            if (stoppedAt <= 0 && !awaitingArtifact) return;
            long ageFrom = stoppedAt > 0 ? stoppedAt : capture.createdAtMillis();
            long maxAge = Math.max(1_000L, recordingContinuationMaxAgeMs);
            if (System.currentTimeMillis() - ageFrom < maxAge) return;
            boolean queued = deviceWork.execute(context.deviceId(), "audio.record.continuation.expire", () -> {
                if (pendingCaptures.get(key) == capture) expirePendingCapture(key, capture, maxAge);
            });
            if (!queued) log.warn("过期录音续接未能进入设备串行队列: device={}, run={}",
                    context.deviceId(), context.runId());
        });
    }

    private PendingCapture withTimeoutStop(PendingCapture capture, String defaultDeviceId, String invocationId) {
        List<StepSummary> summaries = capture.summaries().stream().map(summary -> {
            if (!"audio.record".equals(summary.action())
                    || !Boolean.TRUE.equals(summary.detail().get("awaitingStop"))) return summary;
            String target = summary.target() == null ? defaultDeviceId : summary.target();
            if (!executor.isToggleRecordingTimeoutStopped(target, invocationId)) return summary;
            Map<String, Object> detail = new LinkedHashMap<>(summary.detail());
            detail.put("captureStopped", true);
            detail.put("captureStoppedAtMillis", executor.toggleRecordingStoppedAt(target, invocationId));
            detail.put("timeoutStopped", true);
            return new StepSummary(summary.index(), summary.action(), summary.target(), summary.status(), detail,
                    summary.error());
        }).toList();
        return new PendingCapture(capture.context(), capture.scope(), capture.position(), summaries,
                capture.createdAtMillis());
    }

    private void expirePendingCapture(String key, PendingCapture capture, long maxAgeMillis) {
        if (!pendingCaptures.remove(key, capture)) return;
        FlowContext context = capture.context();
        String invocationId = capture.scope().invocationId();
        List<StepSummary> summaries = new java.util.ArrayList<>(capture.summaries());
        StepSummary lastRecording = summaries.stream().filter(summary -> "audio.record".equals(summary.action()))
                .reduce((previous, latest) -> latest).orElse(null);
        String target = lastRecording == null || lastRecording.target() == null
                ? context.deviceId() : lastRecording.target();
        String captureId = lastRecording != null && lastRecording.detail().get("captureId") instanceof String value
                ? value : null;
        executor.abandonExpiredRecording(target, invocationId, captureId);
        capture.scope().clear();
        String error = "录音停止后超过 " + maxAgeMillis + "ms 未完成续接；已保留已归档产物并结束执行";
        int index = lastRecording == null ? capture.position() : lastRecording.index();
        boolean artifactIdRecorded = lastRecording != null
                && lastRecording.detail().get("artifactId") instanceof String artifactId
                && !artifactId.isBlank();
        summaries.add(new StepSummary(index, "audio.record", target, "failed",
                Map.of("continuationExpired", true, "artifactIdRecorded", artifactIdRecorded), error));
        try {
            runs.complete(context.runId(), context.deviceId(), BusinessRunStore.STATUS_FAILED,
                    index, "audio.record", error, summaries);
        } finally {
            if (context.token() != null && "platform.trigger".equals(context.token().triggerId())) {
                externalInvocations.find(context.deviceId(), context.deployment().id(), context.flowKey())
                        .filter(pending -> pending.invocationId().equals(context.invocationId()))
                        .ifPresent(externalInvocations::complete);
            }
        }
        log.warn("录音续接上下文过期: device={}, deployment={}, flow={}, run={}, maxAgeMs={}",
                context.deviceId(), context.deployment().id(), context.flowKey(), context.runId(), maxAgeMillis);
    }









    /**
     * 续接一次业务流程：按冻结计划线性执行平台步骤。
     *
     * <p>这是 M6 的对外可调用入口（调试接口与 {@code PlatformInteractionEventSink} 之外的调用方）。
     * 调用方负责把它放到正确的线程（{@code DeviceTaskExecutor} 单线程跑道）并在设备租户下执行；
     * 本类不自己搬线程——线程与租户的边界归传输层，这里只做"给定上下文，跑完平台步骤"。</p>
     *
     * @return 这次续接的执行记录（终态）
     */
    public FlowOutcome continueFlow(FlowContext incoming) {
        PendingCapture pending = pendingCaptures.remove(captureKey(incoming));
        FlowContext ctx = pending == null ? incoming : new FlowContext(incoming.deviceId(),
                pending.context().deployment(), incoming.flowKey(), incoming.token(), incoming.initialValues(),
                pending.scope().invocationId(), incoming.runId());
        if (pending != null) runs.clearContinuation(pending.context().runId(), incoming.deviceId());
        String deviceId = ctx.deviceId();
        DeploymentSnapshot deployment = ctx.deployment();

        Optional<FrozenScenePlan> plan = deployment.planOf(deviceId);
        if (plan.isEmpty()) {
            log.warn("部署记录里没有这台设备的冻结计划，无法续接: device={}, deployment={}",
                    deviceId, deployment.id());
            return FlowOutcome.noPlan(ctx);
        }
        FrozenScenePlan frozenPlan = plan.get();
        List<PlanStep> steps = platformStepsFor(frozenPlan, ctx.flowKey());
        LocalDateTime triggeredAt = LocalDateTime.now();
        String triggerSource = ctx.token() == null ? "debug" : ctx.token().triggerId();
        log.debug("业务续接开始: business={}, deployment={}, device={}, flow={}, trigger={}, run={}, platformSteps={}",
                deployment.businessId(), deployment.id(), deviceId,
                ctx.flowKey(), triggerSource, ctx.runId(), steps.size());
        screenOwnership.assign(deviceId, ownershipOf(deployment, ctx.flowKey(), triggerSource, triggeredAt));
        if (steps.isEmpty()) {
            // 没有留在平台的步骤 = 这个环节到终端本地就闭环了，续接无事可做，不是错误。
            log.debug("业务续接无需平台步骤: deployment={}, run={}, device={}, flow={}, status={}",
                    deployment.id(), ctx.runId(), deviceId, ctx.flowKey(), BusinessRunStore.STATUS_PASSED);
            if (ctx.runId() != null && !ctx.runId().isBlank()) {
                runs.complete(ctx.runId(), deviceId, BusinessRunStore.STATUS_PASSED,
                        null, null, null, List.of());
            }
            return FlowOutcome.noop(ctx);
        }

        // 设备触发器没有预先落库的运行记录（外部触发在 ExternalTriggerService、隐含触发在
        // DeploymentFreezeService 里已 begin），这里补一条，让"这次交互开始了"有答案。
        String runId = ctx.runId();
        String invocationId = ctx.invocationId();
        if (runId == null || runId.isBlank()) {
            invocationId = TriggerInvocation.random();
            BusinessRunStore.Run run = runs.begin(deployment.businessId(), deployment.id(),
                    deviceId, ctx.flowKey(),
                    triggerSource, invocationId);
            runId = run.id();
        }
        if (invocationId == null || invocationId.isBlank()) {
            invocationId = TriggerInvocation.random();
        }
        final String finalRunId = runId;
        final String finalInvocationId = pending == null ? invocationId : pending.scope().invocationId();

        boolean suspended = false;
        InvocationScope scope = pending == null ? InvocationScope.shared(finalInvocationId, deployment.id(), sharedResources) : pending.scope();
        try {
            // 外部触发器交给环节的值要先写进作用域，后续步骤的 @引用 才能取到。
            if (pending == null) scope.putAll(ctx.initialValues());
            List<StepSummary> summaries = new java.util.ArrayList<>(pending == null ? List.of() : pending.summaries());
            for (int i = pending == null ? 0 : pending.position(); i < steps.size(); i++) {
                PlanStep step = steps.get(i);
                log.debug("平台步骤开始: deployment={}, run={}, device={}, flow={}, step={}, action={}, targetRole={}",
                        deployment.id(), finalRunId, deviceId, ctx.flowKey(), step.stepIndex(),
                        stepAction(step), step.target());
                StepExecution execution;
                try {
                    execution = executeStep(deviceId, deployment, frozenPlan, step, scope, triggerSource,
                            triggeredAt);
                } catch (RuntimeException e) {
                    String detail = e.getMessage() == null || e.getMessage().isBlank()
                            ? e.getClass().getSimpleName() : e.getMessage();
                    execution = StepExecution.failed(stepAction(step), "平台步骤执行异常: " + detail,
                            step.stepIndex(), deviceId);
                    log.warn("平台步骤抛出异常，按失败步骤收敛: deployment={}, run={}, device={}, flow={}, step={}, action={}, error={}",
                            deployment.id(), finalRunId, deviceId, ctx.flowKey(), step.stepIndex(),
                            stepAction(step), detail, e);
                }
                summaries.addAll(execution.summaries());
                execution.summaries().forEach(summary -> log.debug(
                        "平台步骤设备结果: deployment={}, run={}, sourceDevice={}, flow={}, step={}, action={}, targetDevice={}, status={}, error={}",
                        deployment.id(), finalRunId, deviceId, ctx.flowKey(), summary.index(), summary.action(),
                        summary.target(), summary.status(), summary.error()));
                if (!execution.ok()) {
                    String error = execution.error() != null ? execution.error()
                            : "步骤 " + stepAction(step) + " 执行失败";
                    runs.complete(finalRunId, deviceId, BusinessRunStore.STATUS_FAILED, step.stepIndex(),
                            stepAction(step), error, summaries);
                    log.warn("平台步骤失败，中止续接: deployment={}, run={}, device={}, flow={}, step={}, error={}",
                            deployment.id(), finalRunId, deviceId, ctx.flowKey(), step.stepIndex(), error);
                    return FlowOutcome.failed(ctx, step.stepIndex(), error, summaries);
                }
                boolean awaitingStop = execution.summaries().stream()
                        .anyMatch(summary -> Boolean.TRUE.equals(summary.detail().get("awaitingStop")));
                if (awaitingStop) {
                    FlowContext saved = new FlowContext(deviceId, deployment, ctx.flowKey(), ctx.token(),
                            Map.of(), finalInvocationId, finalRunId);
                    long createdAtMillis = pending == null ? System.currentTimeMillis() : pending.createdAtMillis();
                    List<StepSummary> savedSummaries = summaries.stream().map(summary -> {
                        if (!"audio.record".equals(summary.action())) return summary;
                        Map<String, Object> detail = new LinkedHashMap<>(summary.detail());
                        detail.put("captureInvocationId", scope.invocationId());
                        return new StepSummary(summary.index(), summary.action(), summary.target(),
                                summary.status(), detail, summary.error());
                    }).toList();
                    runs.suspend(finalRunId, deviceId, i, createdAtMillis, savedSummaries);
                    pendingCaptures.put(captureKey(ctx), new PendingCapture(saved, scope, i,
                            savedSummaries, createdAtMillis));
                    suspended = true;
                    return new FlowOutcome(saved, BusinessRunStore.STATUS_PASSED, step.stepIndex(), null,
                            List.copyOf(summaries));
                }
            }

            runs.complete(finalRunId, deviceId, BusinessRunStore.STATUS_PASSED, null, null, null, summaries);
            log.info("业务续接完成: deployment={}, run={}, device={}, flow={}, status={}, steps={}",
                    deployment.id(), finalRunId, deviceId, ctx.flowKey(), BusinessRunStore.STATUS_PASSED,
                    steps.size());
            return FlowOutcome.passed(ctx, summaries);
        } finally {
            // 会话结束时清理资源；录音挂起时保留会话作用域供后续操作使用。
            if (!suspended) {
                executor.cancelRecording(deviceId, finalInvocationId);
                targetDevicesOf(deployment, deviceId).forEach(target -> executor.cancelRecording(target, finalInvocationId));
                scope.clear();
            }
        }
    }

    // ── 上下文恢复 ──────────────────────────────────────────────────────────

    /**
     * 解析上报 token，恢复环节上下文。
     *
     * <p>只接受部署下发时签发、同时绑定 deploymentId 与 flowKey 的 token；不解析自由格式上下文，
     * 也不根据设备当前部署猜测这条上报属于哪一版配置。</p>
     */
    public Optional<FlowContext> resolveReport(String deviceId, String token) {
        Optional<InteractionTokenPort.TokenContext> resolved = tokenService.resolveReport(token);
        if (resolved.isEmpty()) {
            return Optional.empty();
        }
        InteractionTokenPort.TokenContext ref = resolved.get();
        if (!ref.deviceId().equals(deviceId)) {
            log.warn("上报 token 与来源设备不匹配，已丢弃: device={}, tokenDevice={}",
                    deviceId, ref.deviceId());
            return Optional.empty();
        }
        String deploymentId = ref.deploymentId();
        String flowKey = ref.flowKey();
        if (deploymentId == null || deploymentId.isBlank() || flowKey == null || flowKey.isBlank()) {
            return Optional.empty();
        }

        Optional<DeploymentSnapshot> deployment = deployments.find(deploymentId)
                .filter(DeploymentSnapshot::isActive)
                .filter(value -> value.planOf(deviceId).isPresent())
                .filter(value -> DeviceDeploymentSelection.hasAppliedConfig(value, deviceId));
        if (deployment.isEmpty()) {
            log.warn("上报 token 指向的部署未在该设备生效，已丢弃: device={}, deployment={}, flow={}",
                    deviceId, deploymentId, flowKey);
            return Optional.empty();
        }
        // 外部触发与菜单项都落成 wire 上的 platform.trigger，但只有外部触发是"已有活动调用的续接"；
        // 菜单项是设备原生上报的一次全新交互，不能走外部调用续接，否则会因找不到活动调用而被丢弃。
        if ("platform.trigger".equals(ref.triggerId()) && isExternalEntry(deployment.get(), deviceId, flowKey)) {
            Optional<ExternalInvocationRegistry.Pending> pending =
                    externalInvocations.find(deviceId, deploymentId, flowKey);
            if (pending.isEmpty()) {
                Optional<FlowContext> recovered = recoverSuspendedContext(deviceId, deployment.get(), flowKey, ref);
                if (recovered.isPresent()) return recovered;
                runs.findInterruptedRunsOfDevice(deviceId).stream()
                        .filter(run -> deploymentId.equals(run.deploymentId()) && flowKey.equals(run.flowKey()))
                        .forEach(this::failInterruptedRun);
                return Optional.empty();
            }
            if (!externalInvocations.beginContinuation(pending.get())) {
                log.warn("外部触发上报没有可继续的活动调用，已丢弃: device={}, deployment={}, flow={}",
                        deviceId, deploymentId, flowKey);
                return Optional.empty();
            }
            ExternalInvocationRegistry.Pending invocation = pending.get();
            return Optional.of(new FlowContext(deviceId, deployment.get(), flowKey, ref,
                    externalValuesForFlow(flowKey, invocation.values()),
                    invocation.invocationId(), invocation.runId()));
        }
        Optional<FlowContext> recovered = recoverSuspendedContext(deviceId, deployment.get(), flowKey, ref);
        if (recovered.isPresent()) return recovered;
        return Optional.of(new FlowContext(deviceId, deployment.get(), flowKey, ref, Map.of(), null, null));
    }

    /** 该环节的入口是否为外部触发（区别于同为 wire 上 platform.trigger 的菜单项）。 */
    private boolean isExternalEntry(DeploymentSnapshot deployment, String deviceId, String flowKey) {
        return deployment.planOf(deviceId)
                .map(plan -> plan.triggers().entries().stream()
                        .anyMatch(entry -> flowKey.equals(entry.flowKey()) && entry.isExternal()))
                .orElse(false);
    }

    private Optional<FlowContext> recoverSuspendedContext(String deviceId, DeploymentSnapshot deployment,
                                                           String flowKey,
                                                           InteractionTokenPort.TokenContext reportToken) {
        String key = deviceId + ":" + deployment.id() + ":" + flowKey;
        PendingCapture inMemory = pendingCaptures.get(key);
        if (inMemory != null) return Optional.of(new FlowContext(deviceId, deployment, flowKey,
                reportToken, Map.of(), null, null));
        Optional<BusinessRunStore.SuspendedContinuation> saved =
                runs.findSuspendedContinuation(deviceId, deployment.id(), flowKey);
        if (saved.isEmpty()) return Optional.empty();
        return restoreSuspendedContinuation(saved.get(), deployment, reportToken)
                .map(restored -> new FlowContext(deviceId, deployment, flowKey, reportToken, Map.of(), null, null));
    }

    private Optional<FlowContext> restoreSuspendedContinuation(
            BusinessRunStore.SuspendedContinuation continuation, DeploymentSnapshot deployment,
            InteractionTokenPort.TokenContext reportToken) {
        BusinessRunStore.Run run = continuation.run();
        String deviceId = run.deviceId();
        String flowKey = run.flowKey();
        String key = deviceId + ":" + deployment.id() + ":" + flowKey;
        PendingCapture inMemory = pendingCaptures.get(key);
        if (inMemory != null) return Optional.of(inMemory.context());
        FlowContext context = new FlowContext(deviceId, deployment, flowKey, reportToken,
                Map.of(), run.invocationId(), run.id());
        List<StepSummary> summaries = run.stepSummaries();
        StepSummary recording = summaries.stream().filter(summary -> "audio.record".equals(summary.action()))
                .reduce((previous, latest) -> latest).orElse(null);
        String target = recording == null || recording.target() == null ? deviceId : recording.target();
        String captureId = recording != null && recording.detail().get("captureId") instanceof String value
                ? value : null;
        long startedAtMillis = recording != null && recording.detail().get("startedAtMillis") instanceof Number value
                ? value.longValue() : 0L;
        long maxAge = Math.max(1_000L, recordingContinuationMaxAgeMs);
        int flowStepCount = deployment.planOf(deviceId).map(plan -> (int) plan.platformSteps().stream()
                .filter(step -> flowKey.equals(step.flowKey())).count()).orElse(0);
        if (captureId == null || startedAtMillis <= 0
                || continuation.position() < 0 || continuation.position() >= flowStepCount
                || System.currentTimeMillis() - continuation.createdAtMillis() >= maxAge) {
            expireRecoveredContinuation(context, continuation, recording, target, captureId, maxAge);
            return Optional.empty();
        }
        boolean captureStopped = recording != null && Boolean.TRUE.equals(recording.detail().get("captureStopped"));
        long stoppedAtMillis = recording != null && recording.detail().get("captureStoppedAtMillis") instanceof Number value
                ? value.longValue() : 0L;
        boolean timeoutStopped = recording != null && Boolean.TRUE.equals(recording.detail().get("timeoutStopped"));
        String captureInvocationId = recording != null
                && recording.detail().get("captureInvocationId") instanceof String owner ? owner : run.invocationId();
        if (!executor.restoreToggleRecording(target, captureInvocationId, captureId, startedAtMillis,
                captureStopped, stoppedAtMillis, timeoutStopped)) {
            log.warn("当前设备无法恢复录音 toggle 占用，保留续接等待下一次交互: device={}, deployment={}, flow={}, run={}",
                    deviceId, deployment.id(), flowKey, run.id());
            return Optional.empty();
        }
        InvocationScope scope = InvocationScope.shared(captureInvocationId, deployment.id(), sharedResources);
        PendingCapture restored = new PendingCapture(context, scope, continuation.position(), summaries,
                continuation.createdAtMillis());
        PendingCapture raced = pendingCaptures.putIfAbsent(key, restored);
        log.info("平台进程重启后恢复挂起的录音环节: device={}, deployment={}, flow={}, run={}, reportTrigger={}",
                deviceId, deployment.id(), flowKey, run.id(), reportToken.triggerId());
        return Optional.of(raced == null ? context : raced.context());
    }

    private void expireRecoveredContinuation(FlowContext context,
                                            BusinessRunStore.SuspendedContinuation continuation,
                                            StepSummary recording, String target, String captureId,
                                            long maxAgeMillis) {
        executor.abandonExpiredRecording(target, continuation.run().invocationId(), captureId);
        List<StepSummary> summaries = new java.util.ArrayList<>(continuation.run().stepSummaries());
        int index = recording == null ? continuation.position() : recording.index();
        String error = "平台重启后录音续接已超过 " + maxAgeMillis + "ms 或状态不完整；执行已结束";
        summaries.add(new StepSummary(index, "audio.record", target, "failed",
                Map.of("continuationExpired", true), error));
        runs.complete(context.runId(), context.deviceId(), BusinessRunStore.STATUS_FAILED,
                index, "audio.record", error, summaries);
        log.warn("平台重启后的录音续接不能恢复，已终结: device={}, deployment={}, flow={}, run={}",
                context.deviceId(), context.deployment().id(), context.flowKey(), context.runId());
    }

    private static Map<String, Object> externalValuesForFlow(String flowKey, Map<String, Object> values) {
        Map<String, Object> scoped = new LinkedHashMap<>();
        if (values != null) {
            values.forEach((name, value) -> scoped.put(FlowEntry.valueReference(flowKey, name).name(), value));
        }
        return scoped;
    }

    // ── 步骤执行 ────────────────────────────────────────────────────────────

    private StepExecution executeStep(String deviceId,
                                      DeploymentSnapshot deployment,
                                      FrozenScenePlan plan,
                                      PlanStep step,
                                      InvocationScope scope,
                                      String triggerSource,
                                      LocalDateTime triggeredAt) {
        String action = stepAction(step);
        UiResource ui = null;
        if (step.step() != null && step.step().isUiShow()) {
            String uiKey = step.step().ui();
            if (uiKey != null && !uiKey.isBlank()) ui = plan.uisByKey().get(uiKey);
        }
        String sceneId = ui == null ? SceneIdentity.idForFlow(deployment.businessId(), step.flowKey())
                : plan.sceneIdForUi(ui.key());

        // 对端目标集合展开成逐台单播；每台都尝试并分别记录结果。
        DeviceRole target = step.target();
        String executeDevice = deviceId;
        if (target == DeviceRole.TARGET) {
            List<String> targets = targetDevicesOf(deployment, deviceId);
            if ("audio.record".equals(action) && targets.size() > 1) {
                return StepExecution.failed(action, "音频采集必须选择一台目标设备，才能确定环节资源的来源",
                        step.stepIndex(), null);
            }
            if (targets.isEmpty()) {
                return StepExecution.failed(action, "跨设备步骤目标是对端，但部署未绑定对端设备",
                        step.stepIndex(), null);
            }
            List<StepSummary> summaries = new java.util.ArrayList<>();
            List<String> errors = new java.util.ArrayList<>();
            for (String targetDevice : targets) {
                String targetSceneId = ui == null ? sceneId : deployment.planOf(targetDevice)
                        .map(targetPlan -> targetPlan.sceneIdForUi(step.step().ui())).orElse(null);
                PlatformStepExecutor.StepExecution execution = executor.execute(targetDevice, step, scope, ui, targetSceneId, deployment.id());
                summaries.add(new StepSummary(step.stepIndex(), action, targetDevice,
                        execution.ok() ? "ok" : "failed", execution.detail(), execution.error()));
                if (!execution.ok()) errors.add(targetDevice + ": "
                        + (execution.error() == null ? "action_failed" : execution.error()));
            }
            String error = errors.isEmpty() ? null : String.join("; ", errors);
            return new StepExecution(errors.isEmpty(), action, summaries, error);
        }

        // 页面跳转激活目标页面的全部按钮规则，而不是来源环节的规则。
        PlatformStepExecutor.StepExecution execution =
                executor.execute(executeDevice, step, scope, ui, sceneId, deployment.id());

        StepSummary summary = new StepSummary(
                step.stepIndex(), action, executeDevice, execution.ok() ? "ok" : "failed",
                execution.detail(), execution.error());
        return new StepExecution(execution.ok(), action, List.of(summary), execution.error());
    }

    private static Ownership ownershipOf(DeploymentSnapshot deployment,
                                                          String flowKey,
                                                          String triggerSource,
                                                          LocalDateTime triggeredAt) {
        return new Ownership(deployment.businessId(), deployment.id(),
                flowKey, triggerSource, triggeredAt);
    }

    /**
     * 把步骤声明的产出写回作用域，由 {@link PlatformStepExecutor} 在执行时完成——
     * 转换步骤（{@code ai.stt}/{@code ai.tts}）的产出是作用域里的值，不是下发命令的返回值。
     * 本类不再单独处理 {@code produces}（旧路径的 {@code registerProduces} 已随之移除）。
     */

    private List<String> targetDevicesOf(DeploymentSnapshot deployment, String sourceDeviceId) {
        if (deployment.slotBindings().local().equals(sourceDeviceId)) {
            return deployment.slotBindings().targets();
        }
        if (deployment.slotBindings().targets().contains(sourceDeviceId)) {
            return List.of(deployment.slotBindings().local());
        }
        return List.of();
    }

    private List<PlanStep> platformStepsFor(FrozenScenePlan plan, String flowKey) {
        return plan.platformSteps().stream()
                .filter(step -> flowKey.equals(step.flowKey()))
                .toList();
    }

    private static String stepAction(PlanStep step) {
        if (step.action() != null) {
            return step.action();
        }
        return step.step() == null ? null : step.step().action();
    }

    private static String mask(String token) {
        if (token == null || token.length() <= 6) {
            return "***";
        }
        return token.substring(0, 3) + "***" + token.substring(token.length() - 3);
    }

    // ── 结果类型 ────────────────────────────────────────────────────────────

    /** 一次续接的上下文：token 反查出的部署 + 环节 + 执行记录关联。 */
    public record FlowContext(String deviceId,
                              DeploymentSnapshot deployment,
                              String flowKey,
                              InteractionTokenPort.TokenContext token,
                              Map<String, Object> initialValues,
                              String invocationId,
                              String runId) {
    }

    /** 一次续接的结果。 */
    public record FlowOutcome(FlowContext context,
                              String status,
                              Integer stoppedAtIndex,
                              String error,
                              List<StepSummary> stepSummaries) {

        static FlowOutcome noPlan(FlowContext ctx) {
            return new FlowOutcome(ctx, BusinessRunStore.STATUS_FAILED, null, "no_frozen_plan", List.of());
        }

        static FlowOutcome unsupportedPlan(FlowContext ctx, Object version) {
            return new FlowOutcome(ctx, BusinessRunStore.STATUS_FAILED, null,
                    "unsupported_plan_version: " + version, List.of());
        }

        static FlowOutcome invalidPlan(FlowContext ctx, String detail) {
            return new FlowOutcome(ctx, BusinessRunStore.STATUS_FAILED, null,
                    "invalid_frozen_plan: " + detail, List.of());
        }

        static FlowOutcome noop(FlowContext ctx) {
            return new FlowOutcome(ctx, BusinessRunStore.STATUS_PASSED, null, null, List.of());
        }

        static FlowOutcome passed(FlowContext ctx, List<StepSummary> summaries) {
            return new FlowOutcome(ctx, BusinessRunStore.STATUS_PASSED, null, null, summaries);
        }

        static FlowOutcome failed(FlowContext ctx, int stoppedAtIndex, String error,
                                  List<StepSummary> stepSummaries) {
            return new FlowOutcome(ctx, BusinessRunStore.STATUS_FAILED, stoppedAtIndex, error,
                    stepSummaries == null ? List.of() : List.copyOf(stepSummaries));
        }
    }

    /** 单步执行结果。 */
    record StepExecution(boolean ok, String action, List<StepSummary> summaries, String error) {

        static StepExecution ok(String action, StepSummary summary) {
            return new StepExecution(true, action, List.of(summary), null);
        }

        static StepExecution failed(String action, String error, int index, String target) {
            return new StepExecution(false, action,
                    List.of(new StepSummary(index, action, target, "failed", Map.of(), error)), error);
        }
    }
}
