package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.compile.CompileStep;
import com.zwbd.agentnexus.sdui.orchestration.compile.ScenePlanCodec;
import com.zwbd.agentnexus.sdui.orchestration.compile.SceneCompiler;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.store.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.store.BusinessRunStore;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerInvocation;
import com.zwbd.agentnexus.sdui.v2.audio.UplinkAudioCapture;
import com.zwbd.agentnexus.sdui.v2.business.BusinessInteraction;
import com.zwbd.agentnexus.sdui.v2.business.InteractionToken;
import com.zwbd.agentnexus.sdui.v2.business.InteractionTokenService;
import com.zwbd.agentnexus.sdui.v2.display.ScreenOwnershipStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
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
 * （{@code biz:<businessId>:<flowKey>}），从部署记录的冻结计划（{@code ScenePlanCodec} 固化的
 * {@code platformSteps}）里取步骤。两者回答同一个问题——"终端本地跑完、交回平台后，平台接着做什么"——
 * 输入是环节 + 有序步骤列表。</p>
 *
 * <h2>上下文怎么恢复（M6.1）</h2>
 * <p>终端只上报 {@code device_id + token}。上报 token 在签发时带上了
 * {@code contextRef = biz:<businessId>:<flowKey>}（{@code SceneCompiler.bindingOf}），
 * 因此这里能定位到"哪次部署的哪个环节"，再读部署记录的冻结计划取平台步骤。
 * 部署按 {@code activeOfDevice(deviceId)} 反查（按该设备最近签发的有效 token 找部署），
 * 而不是按 {@code businessId} 全表扫。</p>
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
 * <h2>自激 / 回环（M6.4）</h2>
 * <p>同一触发器在一次交互内不得再次激活（R24）。用 {@link InvocationScope} 之外的显式追踪：
 * 见 {@link FlowInvocationGuard}，这里只调用它做"是否已激活"判定。</p>
 */
@Slf4j
@Service
public class FlowRuntimeService {

    private final InteractionTokenService tokenService;
    private final BusinessDeploymentStore deployments;
    private final BusinessRunStore runs;
    private final PlatformStepExecutor executor;
    private final FlowInvocationGuard invocationGuard;
    private final UplinkAudioCapture uplinkAudio;
    private final ScreenOwnershipStore screenOwnership;

    public FlowRuntimeService(InteractionTokenService tokenService,
                              BusinessDeploymentStore deployments,
                              BusinessRunStore runs,
                              PlatformStepExecutor executor,
                              FlowInvocationGuard invocationGuard,
                              UplinkAudioCapture uplinkAudio,
                              ScreenOwnershipStore screenOwnership) {
        this.tokenService = tokenService;
        this.deployments = deployments;
        this.runs = runs;
        this.executor = executor;
        this.invocationGuard = invocationGuard;
        this.uplinkAudio = uplinkAudio;
        this.screenOwnership = screenOwnership;
    }

    // ── 交互上报驱动 ────────────────────────────────────────────────────────

    /**
     * 处理终端的业务交互上报。
     *
     * <p>只在平台自己签发、方向为 {@code REPORT} 的上报 token 上响应；非环节模型的上下文不会
     * 被解释为有效调用。</p>
     */
    @EventListener
    public void onInteraction(BusinessInteraction interaction) {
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
        continueFlow(ctx);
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
    public FlowOutcome continueFlow(FlowContext ctx) {
        String deviceId = ctx.deviceId();
        BusinessDeploymentStore.Deployment deployment = ctx.deployment();

        Optional<Map<String, Object>> plan = deployment.planOf(deviceId);
        if (plan.isEmpty()) {
            log.warn("部署记录里没有这台设备的冻结计划，无法续接: device={}, deployment={}",
                    deviceId, deployment.id());
            return FlowOutcome.noPlan(ctx);
        }
        List<CompileStep> steps = platformStepsFor(plan.get(), ctx.flowKey());
        LocalDateTime triggeredAt = LocalDateTime.now();
        String triggerSource = ctx.token() == null ? "debug" : ctx.token().triggerId();
        screenOwnership.assign(deviceId, ownershipOf(deployment, ctx.flowKey(), triggerSource, triggeredAt));
        if (steps.isEmpty()) {
            // 没有留在平台的步骤 = 这个环节到终端本地就闭环了，续接无事可做，不是错误。
            log.info("环节无平台步骤，续接为空: device={}, flow={}", deviceId, ctx.flowKey());
            return FlowOutcome.noop(ctx);
        }

        // 设备触发器没有预先落库的运行记录（外部触发在 ExternalTriggerService、隐含触发在
        // DeploymentFreezeService 里已 begin），这里补一条，让"这次交互开始了"有答案。
        String runId = ctx.runId();
        String invocationId = ctx.invocationId();
        if (runId == null || runId.isBlank()) {
            invocationId = TriggerInvocation.random();
            BusinessRunStore.Run run = runs.begin(deployment.businessId(), deployment.id(),
                    deployment.businessVersion(), deviceId, ctx.flowKey(),
                    ctx.flowKey(), invocationId);
            runId = run.id();
        }
        if (invocationId == null || invocationId.isBlank()) {
            invocationId = TriggerInvocation.random();
        }
        final String finalRunId = runId;
        final String finalInvocationId = invocationId;

        InvocationScope scope = InvocationScope.restore(finalInvocationId, Map.of());
        // 外部触发器交给环节的值要先写进作用域，后续步骤的 @引用 才能取到。
        scope.putAll(ctx.initialValues());
        hydrateRecordedAudio(deviceId, steps, scope);

        Map<String, Object> summaries = new LinkedHashMap<>();
        for (int i = 0; i < steps.size(); i++) {
            CompileStep step = steps.get(i);
            // 自激 / 回环：同一触发器在一次交互内不得再次激活（R24）
            if (invocationGuard.isSelfTrigger(finalInvocationId, step)) {
                String error = "自激/回环：动作 " + stepAction(step) + " 已在本次交互内触发过";
                runs.complete(finalRunId, deviceId, BusinessRunStore.STATUS_FAILED, i,
                        stepAction(step), error, summaries);
                log.warn("自激回环被中止: device={}, flow={}, step={}, error={}",
                        deviceId, ctx.flowKey(), i, error);
                return FlowOutcome.failed(ctx, i, error);
            }

            StepExecution execution = executeStep(deviceId, deployment, plan.get(), step, scope, triggerSource,
                    triggeredAt);
            summaries.put(String.valueOf(i), execution.summary());
            if (!execution.ok()) {
                String error = execution.error() != null ? execution.error()
                        : "步骤 " + stepAction(step) + " 执行失败";
                runs.complete(finalRunId, deviceId, BusinessRunStore.STATUS_FAILED, i,
                        stepAction(step), error, summaries);
                log.warn("平台步骤失败，中止续接: device={}, flow={}, step={}, error={}",
                        deviceId, ctx.flowKey(), i, error);
                return FlowOutcome.failed(ctx, i, error);
            }
            invocationGuard.markTriggered(finalInvocationId, step);
        }

        invocationGuard.release(finalInvocationId);
        runs.complete(finalRunId, deviceId, BusinessRunStore.STATUS_PASSED, null, null, null, summaries);
        log.info("平台续接完成: device={}, flow={}, steps={}", deviceId, ctx.flowKey(), steps.size());
        return FlowOutcome.passed(ctx, summaries);
    }

    // ── 上下文恢复 ──────────────────────────────────────────────────────────

    /** 上报 token 的 {@code contextRef} 前缀：{@code biz:<businessId>:<flowKey>}。 */
    private static final String CONTEXT_PREFIX = "biz:";

    /**
     * 解析上报 token，恢复环节上下文。
     *
     * <p>只认 {@code biz:} 前缀的 contextRef——那是 {@code SceneCompiler} 写下的环节模型标记；
     * 其他格式一律视为无效上报。</p>
     */
    public Optional<FlowContext> resolveReport(String deviceId, String token) {
        Optional<InteractionToken> resolved = tokenService.resolveReport(token);
        if (resolved.isEmpty()) {
            return Optional.empty();
        }
        InteractionToken ref = resolved.get();
        if (!ref.deviceId().equals(deviceId)) {
            log.warn("上报 token 与来源设备不匹配，已丢弃: device={}, tokenDevice={}",
                    deviceId, ref.deviceId());
            return Optional.empty();
        }
        String contextRef = ref.contextRef();
        if (contextRef == null || !contextRef.startsWith(CONTEXT_PREFIX)) {
            return Optional.empty();
        }
        String flowKey = contextRef.substring(CONTEXT_PREFIX.length());
        int colon = flowKey.lastIndexOf(':');
        if (colon <= 0 || colon == flowKey.length() - 1) {
            log.warn("上报 token 的 contextRef 无法解析出环节 key: {}", contextRef);
            return Optional.empty();
        }
        flowKey = flowKey.substring(colon + 1);

        // D3：部署按"该设备最近签发的有效 token"反查，而不是按 businessId 扫。
        Optional<BusinessDeploymentStore.Deployment> deployment = deployments.activeOfDevice(deviceId);
        if (deployment.isEmpty() || !deployment.get().isActive()) {
            log.warn("上报找不到活动部署，已丢弃: device={}, flow={}", deviceId, flowKey);
            return Optional.empty();
        }
        return Optional.of(new FlowContext(deviceId, deployment.get(), flowKey, ref, Map.of(), null, null));
    }

    // ── 步骤执行 ────────────────────────────────────────────────────────────

    private StepExecution executeStep(String deviceId,
                                      BusinessDeploymentStore.Deployment deployment,
                                      Map<String, Object> plan,
                                      CompileStep step,
                                      InvocationScope scope,
                                      String triggerSource,
                                      LocalDateTime triggeredAt) {
        String action = stepAction(step);

        // 跨设备步骤：目标是对端，执行设备换成对端
        DeviceRole target = step.target();
        String executeDevice = deviceId;
        if (target == DeviceRole.TARGET) {
            String targetDevice = targetDeviceOf(deployment);
            if (targetDevice == null || targetDevice.isBlank()) {
                return StepExecution.failed(action, "跨设备步骤目标是对端，但部署未绑定对端设备");
            }
            executeDevice = targetDevice;
        }

        // ui.show 需要界面资源：从冻结计划的 uis 里按 key 取（D3：不回读当前定义）
        UiResource ui = null;
        if (step.step() != null && step.step().isUiShow()) {
            String uiKey = step.step().ui();
            if (uiKey != null && !uiKey.isBlank()) {
                ui = ScenePlanCodec.uisOf(plan).get(uiKey);
            }
        }
        // 屏幕下发要携带 scene_id 原子激活规则组（§15.7 硬约束：scene 按环节分配）
        String sceneId = SceneCompiler.sceneIdOf(step.flowKey());

        if (step.step() != null && step.step().isUiShow()) {
            screenOwnership.assign(executeDevice,
                    ownershipOf(deployment, step.flowKey(), triggerSource, triggeredAt));
        }

        PlatformStepExecutor.StepExecution execution =
                executor.execute(executeDevice, step, scope, ui, sceneId);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("index", step.stepIndex());
        summary.put("action", action);
        summary.put("target", executeDevice);
        summary.put("status", execution.ok() ? "ok" : "failed");
        summary.put("detail", execution.detail());
        if (!execution.ok()) {
            summary.put("error", execution.error());
            return StepExecution.failed(action, execution.error());
        }
        return StepExecution.ok(action, summary);
    }

    private static ScreenOwnershipStore.Ownership ownershipOf(BusinessDeploymentStore.Deployment deployment,
                                                               String flowKey,
                                                               String triggerSource,
                                                               LocalDateTime triggeredAt) {
        return new ScreenOwnershipStore.Ownership(deployment.businessId(), deployment.id(),
                deployment.businessVersion(), flowKey, triggerSource, triggeredAt);
    }

    /**
     * 把步骤声明的产出写回作用域，由 {@link PlatformStepExecutor} 在执行时完成——
     * 转换步骤（{@code ai.stt}/{@code ai.tts}）的产出是作用域里的值，不是下发命令的返回值。
     * 本类不再单独处理 {@code produces}（旧路径的 {@code registerProduces} 已随之移除）。
     */

    private String targetDeviceOf(BusinessDeploymentStore.Deployment deployment) {
        Object raw = deployment.slotBindings().get("target");
        return raw == null ? null : String.valueOf(raw);
    }

    private List<CompileStep> platformStepsFor(Map<String, Object> plan, String flowKey) {
        List<CompileStep> steps = ScenePlanCodec.platformStepsOf(plan);
        return steps.stream()
                .filter(step -> flowKey.equals(step.flowKey()))
                .toList();
    }

    private static String stepAction(CompileStep step) {
        if (step.action() != null) {
            return step.action();
        }
        return step.step() == null ? null : step.step().action();
    }

    /**
     * 终端的 {@code audio.record.stop} 不会把 PCM 塞进 interaction 事件；它先经二进制上行归档，
     * 再由该次 report 续接取走。仅给本环节平台 STT 所引用、且尚未有值的 audio 引用注入，避免
     * “最近录音”污染文字/TTS 等其它值来源。
     */
    private void hydrateRecordedAudio(String deviceId, List<CompileStep> steps, InvocationScope scope) {
        List<String> missingAudioReferences = steps.stream()
                .filter(step -> step.step() != null && "ai.stt".equals(step.step().action()))
                .map(step -> step.step().with().get("audio"))
                .filter(argument -> argument instanceof ValueArgument.Reference)
                .map(ValueArgument::reference)
                .filter(reference -> reference != null && !scope.has(reference))
                .map(reference -> reference.name())
                .distinct()
                .toList();
        if (missingAudioReferences.isEmpty()) {
            return;
        }
        uplinkAudio.takeCompleted(deviceId).ifPresent(audio -> {
            missingAudioReferences.forEach(reference -> scope.put(reference, audio.payload()));
            log.info("已把上行录音注入本次续接: device={}, artifact={}, references={}",
                    deviceId, audio.artifactId(), missingAudioReferences);
        });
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
                              BusinessDeploymentStore.Deployment deployment,
                              String flowKey,
                              InteractionToken token,
                              Map<String, Object> initialValues,
                              String invocationId,
                              String runId) {
    }

    /** 一次续接的结果。 */
    public record FlowOutcome(FlowContext context,
                              String status,
                              Integer stoppedAtIndex,
                              String error,
                              Map<String, Object> stepSummaries) {

        static FlowOutcome noPlan(FlowContext ctx) {
            return new FlowOutcome(ctx, BusinessRunStore.STATUS_FAILED, null, "no_frozen_plan", Map.of());
        }

        static FlowOutcome noop(FlowContext ctx) {
            return new FlowOutcome(ctx, BusinessRunStore.STATUS_PASSED, null, null, Map.of());
        }

        static FlowOutcome passed(FlowContext ctx, Map<String, Object> summaries) {
            return new FlowOutcome(ctx, BusinessRunStore.STATUS_PASSED, null, null, summaries);
        }

        static FlowOutcome failed(FlowContext ctx, int stoppedAtIndex, String error) {
            return new FlowOutcome(ctx, BusinessRunStore.STATUS_FAILED, stoppedAtIndex, error, Map.of());
        }
    }

    /** 单步执行结果。 */
    record StepExecution(boolean ok, String action, Map<String, Object> summary, String error) {

        static StepExecution ok(String action, Map<String, Object> summary) {
            return new StepExecution(true, action, summary, null);
        }

        static StepExecution failed(String action, String error) {
            return new StepExecution(false, action, Map.of(), error);
        }
    }
}
