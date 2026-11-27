package com.zwbd.agentnexus.sdui.v2.deploy;

import com.zwbd.agentnexus.sdui.orchestration.contract.ExternalTriggerRuntimePort;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceDeploymentSelection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership.Ownership;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.runtime.ExternalInvocationRegistry;
import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import com.zwbd.agentnexus.sdui.v2.business.TriggerBinding;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Optional;
import java.util.LinkedHashMap;
import java.time.LocalDateTime;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** Executes an external trigger through the active v2 terminal binding and waits for platform continuation. */
@Component
@Slf4j
public class V2ExternalTriggerRuntimeAdapter implements ExternalTriggerRuntimePort {

    private static final long CONTINUATION_TIMEOUT_SECONDS = 120;

    private final BusinessConfigService businessConfigs;
    private final ExternalInvocationRegistry externalInvocations;
    private final PrimaryViewPublisher primaryViews;
    private final BusinessDeploymentStore deployments;
    private final BusinessRunStore runs;
    private final ScreenOwnership screenOwnership;
    private final FlowRuntimePorts.DeviceWork deviceWork;


    private static final class DeviceExecutionLock {
        private final ReentrantLock lock = new ReentrantLock(true);
        private final AtomicInteger users = new AtomicInteger();
    }
    private final Map<String, DeviceExecutionLock> deviceExecutionLocks = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Void>> activeDeviceInteractions = new ConcurrentHashMap<>();

    private final long continuationTimeoutSeconds;
    private final int maxQueuedPerDevice;
    private final long lateReportGraceMs;

    @Autowired
    public V2ExternalTriggerRuntimeAdapter(BusinessConfigService businessConfigs,
                                           ExternalInvocationRegistry externalInvocations,
                                           PrimaryViewPublisher primaryViews,
                                           BusinessDeploymentStore deployments,
                                           BusinessRunStore runs,
                                           ScreenOwnership screenOwnership,
                                           FlowRuntimePorts.DeviceWork deviceWork,
                                           V2ProtocolProperties properties) {
        this(businessConfigs, externalInvocations, primaryViews, deployments, screenOwnership,
                deviceWork, properties.getExternalTriggerContinuationTimeoutSeconds(),
                properties.getExternalTriggerQueueDepth(),
                properties.getExternalTriggerLateReportGraceMs(), runs);
    }

    public V2ExternalTriggerRuntimeAdapter(BusinessConfigService businessConfigs,
                                           ExternalInvocationRegistry externalInvocations,
                                           PrimaryViewPublisher primaryViews,
                                           BusinessDeploymentStore deployments,
                                           ScreenOwnership screenOwnership,
                                           FlowRuntimePorts.DeviceWork deviceWork) {
        this(businessConfigs, externalInvocations, primaryViews, deployments, screenOwnership,
                deviceWork, CONTINUATION_TIMEOUT_SECONDS, 32, 120_000L);
    }

    V2ExternalTriggerRuntimeAdapter(BusinessConfigService businessConfigs,
                                    ExternalInvocationRegistry externalInvocations,
                                    PrimaryViewPublisher primaryViews,
                                    BusinessDeploymentStore deployments,
                                    ScreenOwnership screenOwnership,
                                    FlowRuntimePorts.DeviceWork deviceWork,
                                    long continuationTimeoutSeconds) {
        this(businessConfigs, externalInvocations, primaryViews, deployments, screenOwnership,
                deviceWork, continuationTimeoutSeconds, 32, 120_000L);
    }

    V2ExternalTriggerRuntimeAdapter(BusinessConfigService businessConfigs,
                                    ExternalInvocationRegistry externalInvocations,
                                    PrimaryViewPublisher primaryViews,
                                    BusinessDeploymentStore deployments,
                                    ScreenOwnership screenOwnership,
                                    FlowRuntimePorts.DeviceWork deviceWork,
                                    long continuationTimeoutSeconds,
                                    int maxQueuedPerDevice) {
        this(businessConfigs, externalInvocations, primaryViews, deployments, screenOwnership,
                deviceWork, continuationTimeoutSeconds, maxQueuedPerDevice, 120_000L);
    }

    V2ExternalTriggerRuntimeAdapter(BusinessConfigService businessConfigs,
                                    ExternalInvocationRegistry externalInvocations,
                                    PrimaryViewPublisher primaryViews,
                                    BusinessDeploymentStore deployments,
                                    ScreenOwnership screenOwnership,
                                    FlowRuntimePorts.DeviceWork deviceWork,
                                    long continuationTimeoutSeconds,
                                    int maxQueuedPerDevice,
                                    long lateReportGraceMs) {
        this(businessConfigs, externalInvocations, primaryViews, deployments, screenOwnership,
                deviceWork, continuationTimeoutSeconds, maxQueuedPerDevice, lateReportGraceMs, null);
    }

    private V2ExternalTriggerRuntimeAdapter(BusinessConfigService businessConfigs,
                                           ExternalInvocationRegistry externalInvocations,
                                           PrimaryViewPublisher primaryViews,
                                           BusinessDeploymentStore deployments,
                                           ScreenOwnership screenOwnership,
                                           FlowRuntimePorts.DeviceWork deviceWork,
                                           long continuationTimeoutSeconds,
                                           int maxQueuedPerDevice,
                                           long lateReportGraceMs,
                                           BusinessRunStore runs) {
        this.businessConfigs = businessConfigs;
        this.externalInvocations = externalInvocations;
        this.primaryViews = primaryViews;
        this.deployments = deployments;
        this.runs = runs;
        this.screenOwnership = screenOwnership;
        this.deviceWork = deviceWork;
        this.continuationTimeoutSeconds = Math.max(1L, continuationTimeoutSeconds);
        this.maxQueuedPerDevice = Math.max(0, maxQueuedPerDevice);
        this.lateReportGraceMs = Math.max(0L, lateReportGraceMs);
    }

    @Override
    public Result trigger(DeploymentSnapshot deployment, String deviceId, String flowKey,
                          String runId, String invocationId, Map<String, Object> values) {
        boolean[] queueFull = {false};
        DeviceExecutionLock deviceLock = deviceExecutionLocks.compute(deviceId, (id, current) -> {
            DeviceExecutionLock selected = current == null ? new DeviceExecutionLock() : current;
            int alreadyAdmitted = selected.users.get();
            if (alreadyAdmitted > 0 && alreadyAdmitted - 1 >= maxQueuedPerDevice) {
                queueFull[0] = true;
                return selected;
            }
            selected.users.incrementAndGet();
            return selected;
        });
        if (queueFull[0]) {
            log.warn("外部业务触发队列已满: device={}, limit={}", deviceId, maxQueuedPerDevice);
            return new Result(false, "external_trigger_queue_full");
        }
        deviceLock.lock.lock();
        try {
            awaitPreviousInteraction(deviceId);
            return triggerSerially(deployment, deviceId, flowKey, runId, invocationId, values);
        } finally {
            deviceLock.lock.unlock();
            deviceExecutionLocks.computeIfPresent(deviceId, (id, current) ->
                    current == deviceLock && current.users.decrementAndGet() == 0 ? null : current);
        }
    }

    private Result triggerSerially(DeploymentSnapshot deployment, String deviceId, String flowKey,
                                   String runId, String invocationId, Map<String, Object> values) {
        return triggerAndTrackView(deployment, deviceId, flowKey, runId, invocationId, values);
    }





    private Result triggerAndTrackView(DeploymentSnapshot deployment, String deviceId, String flowKey,
                                      String runId, String invocationId, Map<String, Object> values) {
        boolean hasPlatformSteps = deployment.planOf(deviceId)
                .map(plan -> plan.platformSteps().stream().anyMatch(step -> flowKey.equals(step.flowKey())))
                .orElse(false);
        ExternalInvocationRegistry.Pending pending = null;
        if (hasPlatformSteps) {
            pending = externalInvocations.register(deviceId, deployment.id(), flowKey,
                    runId, invocationId, values).orElse(null);
            if (pending == null) {
                return new Result(false, "external_flow_busy");
            }
            CompletableFuture<Void> completion = pending.completed().handle((ignored, error) -> null);
            activeDeviceInteractions.put(deviceId, completion);
            completion.whenComplete((ignored, error) -> activeDeviceInteractions.remove(deviceId, completion));
        }

        try {
            String token = triggerTokenOf(deployment, deviceId, flowKey).orElse(null);
            if (token == null) {
                externalInvocations.cancel(pending, null);
                return new Result(false, "external_trigger_binding_not_applied");
            }
            String sceneId = deployment.appliedConfigOf(deviceId)
                    .map(config -> BusinessConfig.fromPersisted(deviceId, config).sceneIdOfToken(token)).orElse(null);
            if (sceneId == null) {
                externalInvocations.cancel(pending, null);
                return new Result(false, "external_trigger_scene_missing");
            }
            CompletableFuture<PlatformRequestService.Outcome> admitted = new CompletableFuture<>();
            boolean queued = deviceWork.execute(deviceId, "external-trigger.admit", () -> {
                try {
                    var activated = primaryViews.reactivateScene(deviceId, sceneId).join();
                    if (!activated.ok()) { admitted.complete(activated); return; }
                    admitted.complete(businessConfigs.trigger(deviceId, token).join());
                } catch (RuntimeException error) { admitted.completeExceptionally(error); }
            });
            if (!queued) {
                externalInvocations.cancel(pending, null);
                return new Result(false, "device_queue_full");
            }
            PlatformRequestService.Outcome request = admitted.join();
            if (!request.ok()) {
                externalInvocations.cancel(pending, null);
                return new Result(false, request.error());
            }
            if (pending != null) {
                pending.completed().get(continuationTimeoutSeconds, TimeUnit.SECONDS);
            }
            return new Result(true, null);
        } catch (Exception e) {
            // Once the terminal trigger was accepted, timeout only means the HTTP caller stopped
            // waiting. The report may already be queued on the device task stripe and still needs
            // this invocation's values/run id to continue the frozen flow.
            if (e instanceof java.util.concurrent.TimeoutException && pending != null) {
                ExternalInvocationRegistry.Pending expiring = pending;
                CompletableFuture.delayedExecutor(lateReportGraceMs, TimeUnit.MILLISECONDS).execute(() -> {
                    if (externalInvocations.expire(expiring, "external_report_timeout")) {
                        log.warn("外部触发等待终端上报超时并已清理: device={}, deployment={}, flow={}, run={}",
                                deviceId, deployment.id(), flowKey, runId);
                    }
                });
                return new Result(true, null);
            }
            externalInvocations.cancel(pending, e);
            String reason = e.getCause() == null ? e.getMessage() : e.getCause().getMessage();
            return new Result(false, reason == null || reason.isBlank() ? e.getClass().getSimpleName() : reason);
        }
    }



    @EventListener
    public void restoreExternalReportWaits(
            com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent event) {
        if (runs == null || event == null || event.deviceId() == null) return;
        for (BusinessRunStore.SuspendedContinuation continuation : runs
                .findExternalReportWaitsOfDevice(event.deviceId())) {
            BusinessRunStore.Run run = continuation.run();
            DeploymentSnapshot deployment = deployments.find(run.deploymentId())
                    .filter(DeploymentSnapshot::isActive)
                    .filter(value -> DeviceDeploymentSelection.hasAppliedConfig(value, event.deviceId()))
                    .orElse(null);
            if (!event.deploymentsRecovered() || deployment == null) {
                runs.complete(run.id(), run.deviceId(), BusinessRunStore.STATUS_FAILED, 0,
                        "platform.trigger", "外部触发等待报告时平台重启，但原部署未能恢复",
                        java.util.List.of(new com.zwbd.agentnexus.sdui.orchestration.run.StepSummary(
                                0, "platform.trigger", run.deviceId(), "failed",
                                Map.of("restartRecovery", false), "deployment_unavailable")));
                continue;
            }
            long maxWaitMillis = Math.max(0L, continuationTimeoutSeconds * 1000L + lateReportGraceMs);
            long elapsedMillis = Math.max(0L, System.currentTimeMillis() - continuation.createdAtMillis());
            long remainingMillis = maxWaitMillis - elapsedMillis;
            if (remainingMillis <= 0) {
                runs.complete(run.id(), run.deviceId(), BusinessRunStore.STATUS_FAILED, 0,
                        "platform.interaction.report", "external_report_timeout",
                        java.util.List.of(new com.zwbd.agentnexus.sdui.orchestration.run.StepSummary(
                                0, "platform.interaction.report", run.deviceId(), "failed",
                                Map.of("restartRecovery", true), "external_report_timeout")));
                continue;
            }
            ExternalInvocationRegistry.Pending pending = externalInvocations.restore(
                    run.deviceId(), run.deploymentId(), run.flowKey(), run.id(), run.invocationId(),
                    continuation.createdAtMillis(), continuation.values()).orElse(null);
            if (pending == null) continue;
            CompletableFuture<Void> completion = pending.completed().handle((ignored, error) -> null);
            if (activeDeviceInteractions.putIfAbsent(run.deviceId(), completion) != null) {
                externalInvocations.cancel(pending, new IllegalStateException("external_wait_restore_conflict"));
                runs.complete(run.id(), run.deviceId(), BusinessRunStore.STATUS_FAILED, 0,
                        "platform.interaction.report", "external_wait_restore_conflict",
                        java.util.List.of(new com.zwbd.agentnexus.sdui.orchestration.run.StepSummary(
                                0, "platform.interaction.report", run.deviceId(), "failed",
                                Map.of("restartRecovery", false), "external_wait_restore_conflict")));
                continue;
            }
            completion.whenComplete((ignored, error) -> activeDeviceInteractions.remove(run.deviceId(), completion));
            CompletableFuture.delayedExecutor(remainingMillis, TimeUnit.MILLISECONDS).execute(() -> {
                if (externalInvocations.expire(pending, "external_report_timeout")) {
                    log.warn("平台重启恢复的外部触发等待超时并已清理: device={}, deployment={}, flow={}, run={}",
                            run.deviceId(), run.deploymentId(), run.flowKey(), run.id());
                }
            });
        }
    }



    private void awaitPreviousInteraction(String deviceId) {
        CompletableFuture<Void> active = activeDeviceInteractions.get(deviceId);
        if (active == null) return;
        active.join();
        activeDeviceInteractions.remove(deviceId, active);
    }

    private Optional<String> triggerTokenOf(DeploymentSnapshot deployment, String deviceId, String flowKey) {
        return deployment.appliedConfigOf(deviceId)
                .map(config -> BusinessConfig.fromPersisted(deviceId, config))
                .stream()
                .flatMap(config -> config.scenes().stream())
                .filter(scene -> flowKey.equals(scene.name()))
                .flatMap(scene -> scene.bindings().stream())
                .filter(TriggerBinding::isPlatformTrigger)
                .map(TriggerBinding::token)
                .filter(token -> token != null && !token.isBlank())
                .findFirst();
    }
}
