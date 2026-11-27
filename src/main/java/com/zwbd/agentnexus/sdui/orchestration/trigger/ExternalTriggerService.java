package com.zwbd.agentnexus.sdui.orchestration.trigger;

import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceDeploymentSelection;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.ExternalTriggerRuntimePort;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenPort;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership.Ownership;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 外部触发器的入站入口 —— 把"一次云端调用"变成"激活一个环节"。
 *
 * <h2>入口很薄，薄在哪里</h2>
 * <p>业务模型 §3 规定外部触发器的配置只有**名称 + 交给环节的值**，其余全是平台功能。
 * 本类就是那些"其余"：找凭据、找部署、找环节、校验值、去重、登记。它**不做**执行——
 * 步骤怎么跑归 M6，屏幕怎么推归 M5。这样切分的原因是执行会随 M5/M6 长出很多东西，
 * 而"这次调用该进哪个环节"的答案从第一天起就是确定的，混在一起会让后者反复被前者牵动。</p>
 *
 * <h2>作用域鉴权落在哪一行</h2>
 * <p>不在本类里写一行 if，而是落在 {@code deploymentStore.find(deploymentId)} 这一步：
 * 部署记录是**租户表**，查询天然按调用方租户过滤。于是"调用的租户里没有这份部署"
 * 与"这个业务没装"是同一条路径、同一个结论——不需要一处额外的权限判断，
 * 也就不会出现"某条分支忘了判权限"。设备侧的绑定则由
 * {@code deployment.deviceIds().contains(deviceId)} 兜住，那是**绑定事实**而不是权限判断。</p>
 *
 * <h2>为什么去重查的是执行记录表</h2>
 * <p>R18 只允许一张执行记录表，而"这次交互是否已经开始"正是它已经写下的事实。
 * 另立一张幂等表会出现两个真值不一致的窗口（幂等表说没来过、执行记录里有一条），
 * 且只在并发或部分失败时暴露。</p>
 */
@Slf4j
@Service
public class ExternalTriggerService {

    private final InteractionTokenPort tokenService;
    private final BusinessDeploymentStore deployments;
    private final BusinessRunStore runs;
    private final ScreenOwnership screenOwnership;
    private final ExternalTriggerRuntimePort externalRuntime;

    public ExternalTriggerService(InteractionTokenPort tokenService,
                                  BusinessDeploymentStore deployments,
                                  BusinessRunStore runs,
                                  ScreenOwnership screenOwnership,
                                  ExternalTriggerRuntimePort externalRuntime) {
        this.tokenService = tokenService;
        this.deployments = deployments;
        this.runs = runs;
        this.screenOwnership = screenOwnership;
        this.externalRuntime = externalRuntime;
    }

    /**
     * 受理一次外部调用。
     *
     * @param businessId     路径上的业务 id；与凭据所属部署不一致时拒绝
     * @param triggerName    路径上的触发器名（路由键的前半截）
     * @param credential     凭据（路由键的后半截：它标识"这台设备上的这个业务实例"）
     * @param idempotencyKey 调用方给的幂等键；为空表示调用方接受"重复投递即两次业务"
     * @param values         交给环节的值
     */
    public TriggerOutcome accept(String businessId,
                                 String triggerName,
                                 String credential,
                                 String idempotencyKey,
                                 Map<String, Object> values) {
        if (triggerName == null || triggerName.isBlank()) {
            return reject(TriggerOutcome.Codes.UNKNOWN_TRIGGER, 404, "没有指定触发器名称", List.of());
        }
        Optional<InteractionTokenPort.TokenContext> resolved = tokenService.resolveExternal(credential);
        if (resolved.isEmpty()) {
            return reject(TriggerOutcome.Codes.UNKNOWN_CREDENTIAL, 401,
                    "凭据无效（不存在、已撤销，或不是对外凭据）", List.of());
        }
        InteractionTokenPort.TokenContext token = resolved.get();
        String deploymentId = token.deploymentId();
        if (deploymentId == null || deploymentId.isBlank()) {
            // 对外凭据在签发时必然绑定部署（D3）。缺了它就是这张行被改坏了，不能猜一个部署。
            return reject(TriggerOutcome.Codes.UNKNOWN_CREDENTIAL, 401,
                    "凭据没有绑定部署，无法确定该激活哪份冻结配置", List.of());
        }

        // 作用域：这一查询按调用方租户过滤，查不到即"不属于调用方 / 未装上 / 已卸下"
        Optional<DeploymentSnapshot> found = deployments.find(deploymentId);
        if (found.isEmpty() || !found.get().isActive()) {
            return reject(TriggerOutcome.Codes.NO_ACTIVE_DEPLOYMENT, 404,
                    "当前作用域下找不到仍然生效的部署：" + deploymentId, List.of());
        }
        DeploymentSnapshot deployment = found.get();
        if (businessId != null && !businessId.isBlank() && !businessId.equals(deployment.businessId())) {
            return reject(TriggerOutcome.Codes.BUSINESS_MISMATCH, 404,
                    "凭据属于业务 " + deployment.businessId() + "，不是 " + businessId, List.of());
        }

        String deviceId = token.deviceId();
        if (!deployment.deviceIds().contains(deviceId)) {
            return reject(TriggerOutcome.Codes.SCOPE_MISMATCH, 403,
                    "凭据所属设备不在这次部署的绑定里：" + deviceId, List.of());
        }

        if (!DeviceDeploymentSelection.hasAppliedConfig(deployment, deviceId)) {
            return reject(TriggerOutcome.Codes.INSTANCE_NOT_APPLIED, 409,
                    "此设备尚未确认安装该业务实例，或实例正在卸载", List.of());
        }

        Optional<FrozenScenePlan> plan = deployment.planOf(deviceId);
        if (plan.isEmpty()) {
            return reject(TriggerOutcome.Codes.NO_FROZEN_PLAN, 409,
                    "部署记录里没有这台设备的冻结计划：" + deviceId, List.of());
        }
        TriggerCatalog catalog = plan.get().triggers();

        Optional<TriggerEntry> entry = catalog.external(triggerName.trim());
        if (entry.isEmpty()) {
            return reject(TriggerOutcome.Codes.UNKNOWN_TRIGGER, 404,
                    "这个业务里没有名为 " + triggerName.trim() + " 的外部触发器",
                    List.of("已登记的对外方法名：" + catalog.externalRoutes().keySet()));
        }

        TriggerInvocation.Validation validation = TriggerInvocation.validate(entry.get().values(), values);
        if (!validation.ok()) {
            return reject(TriggerOutcome.Codes.INVALID_VALUES, 400, "交给环节的值不符合触发器声明",
                    validation.problems());
        }

        String source = entry.get().source();
        String invocationId = TriggerInvocation.idFor(deploymentId, deviceId, source, idempotencyKey);
        Optional<BusinessRunStore.Run> existing = runs.findByInvocationId(deviceId, invocationId);
        if (existing.isPresent()) {
            BusinessRunStore.Run run = existing.get();
            log.info("重复投递被去重: device={}, trigger={}, invocation={}, run={}",
                    deviceId, source, invocationId, run.id());
            return new TriggerOutcome.Accepted(invocation(run, idempotencyKey, true));
        }

        // 值只在本次交互内有效（业务模型 §3），不进入已完成运行的历史快照。
        // 若外部触发需要等待设备首报，则 BusinessRunStore 只在活动续接期间暂存它们，
        // 以支持平台重启恢复；报告认领或运行终结时立即清除。
        BusinessRunStore.Run run;
        try {
            run = runs.begin(deployment.businessId(), deploymentId,
                    deviceId, entry.get().flowKey(), source, invocationId);
        } catch (DataIntegrityViolationException concurrentDuplicate) {
            // The unique (device_id, invocation_id) index arbitrates concurrent first deliveries.
            // The losing request must observe the winner as an idempotent replay, not return 500.
            Optional<BusinessRunStore.Run> created = runs.findByInvocationId(deviceId, invocationId);
            if (created.isEmpty()) {
                throw concurrentDuplicate;
            }
            BusinessRunStore.Run concurrentWinner = created.get();
            log.info("并发幂等请求复用执行记录: business={}, deployment={}, device={}, trigger={}, invocation={}, run={}, status={}",
                    businessId, deploymentId, deviceId, source, invocationId, concurrentWinner.id(),
                    concurrentWinner.status());
            return new TriggerOutcome.Accepted(invocation(concurrentWinner, idempotencyKey, true));
        }

        boolean hasPlatformSteps = plan.get().platformSteps().stream()
                .anyMatch(step -> entry.get().flowKey().equals(step.flowKey()));
        ExternalTriggerRuntimePort.Result execution;
        try {
            execution = externalRuntime.trigger(deployment, deviceId, entry.get().flowKey(),
                    run.id(), invocationId, validation.values());
        } catch (RuntimeException e) {
            String reason = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName() : e.getMessage();
            execution = new ExternalTriggerRuntimePort.Result(false, reason);
        }
        if (!execution.accepted()) {
            String error = execution.error() == null || execution.error().isBlank()
                    ? "external_trigger_failed" : execution.error();
            runs.complete(run.id(), deviceId, BusinessRunStore.STATUS_FAILED,
                    0, "business.trigger", error, List.of());
        } else {
            if (!hasPlatformSteps) {
                runs.complete(run.id(), deviceId, BusinessRunStore.STATUS_PASSED,
                        null, null, null, List.of());
            } else {
                BusinessRunStore.Run continued = runs.findByInvocationId(deviceId, invocationId).orElse(run);
                // A successful terminal trigger with platform steps is accepted even if the HTTP
                // caller's wait window ended first. Keep the run truthful as running until the
                // report-driven continuation writes its actual terminal result.
                run = continued;
            }
        }
        BusinessRunStore.Run finished = runs.findByInvocationId(deviceId, invocationId).orElse(run);
        log.info("外部触发处理完成: business={}, deployment={}, trigger={}, device={}, flow={}, invocation={}, run={}, status={}, terminal={}, stoppedAt={}, error={}",
                deployment.businessId(), deploymentId, source, deviceId,
                entry.get().flowKey(), invocationId, finished.id(), finished.status(), finished.isTerminal(),
                finished.stoppedAtIndex(), finished.error());
        return new TriggerOutcome.Accepted(invocation(finished, idempotencyKey, false));
    }

    private static TriggerOutcome.Invocation invocation(BusinessRunStore.Run run, String idempotencyKey,
                                                        boolean duplicate) {
        return new TriggerOutcome.Invocation(run.invocationId(), run.id(), run.businessId(), run.deploymentId(),
                 run.deviceId(), run.flowKey(), run.triggerSource(), idempotencyKey,
                duplicate, run.startedAt(), run.status(), run.isTerminal(), run.stoppedAtIndex(), run.stoppedAtAction(),
                run.error(), run.stepSummaries());
    }

    private TriggerOutcome reject(String code, int status, String message, List<String> details) {
        log.warn("外部触发被拒绝: code={}, httpStatus={}", code, status);
        return new TriggerOutcome.Rejected(code, status, message, details);
    }
}
