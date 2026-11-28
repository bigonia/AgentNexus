package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;
import com.zwbd.agentnexus.sdui.orchestration.validate.SceneBudget;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * M8 部署下发：把一份**已冻结**的部署记录真正推给设备。
 *
 * <h2>"冻结"与"下发"为什么要分开</h2>
 * <p>{@code DeploymentFreezeService} 只把"这一版被冻结了"落库，**不碰终端**；本类才是那个把配置
 * 推给终端、把主视图推上屏的动作。分开的理由是两者会分别失败：设备离线时配置推不下去（R17：
 * 不下发、不排队、明确失败），但"被冻结了"仍然是事实，之后上线手动重试要用的正是这份冻结记录。
 * 若合成一步，离线部署就什么都不留，用户看不出"我点过部署"。</p>
 *
 * <h2>逐台状态、不回滚</h2>
 * <p>一次部署涉及多台设备，某台离线或拒绝，只更新那一台的状态（{@code updateDeviceStatus}），
 * 已经装好的那几台**不动**（R17 / R19）。所以本类按设备逐个处理，任何一台的失败都不中断其余设备。</p>
 *
 * <h2>下发序列（每台设备）</h2>
 * <ol>
 *   <li>把冻结计划交给 runtime adapter 转成设备规则组草稿；</li>
 *   <li>注入 token 与版本号（{@code prepareForDeployment}，上报 token 带 {@code deploymentId} +
 *       {@code flowKey}，M6 完整闭环的钥匙）；</li>
 *   <li>{@code business.scenes.replace} 下发；</li>
 *   <li>下发成功后调用显式初始化入口；界面由环节中的展示步骤决定。</li>
 * </ol>
 *
 * <h2>离线语义</h2>
 * <p>设备离线时第 3 步会在 {@code NOT_CONNECTED} 上失败。本类把它记成 {@code skipped}
 * （"离线未下发"），而不是 {@code failed}——离线是"还没装上"，不是"装坏了"；上线后调用方对这台
 * 设备重新调用本类即可（手动重试）。</p>
 */
@Slf4j
@Service
public class DeploymentService {

    private final BusinessDeploymentStore deployments;
    private final DeploymentRuntimePort runtime;
    private final BusinessRunStore runs;
    private final BusinessMaterialService materials;
    private final com.zwbd.agentnexus.sdui.orchestration.resource.DeploymentMaterialPreparationService materialPreparation;
    private final java.util.concurrent.locks.ReentrantLock[] maintenanceLocks =
            java.util.stream.IntStream.range(0, 256)
                    .mapToObj(index -> new java.util.concurrent.locks.ReentrantLock()).toArray(
                            java.util.concurrent.locks.ReentrantLock[]::new);

    public DeploymentService(BusinessDeploymentStore deployments, DeploymentRuntimePort runtime,
                             BusinessRunStore runs, BusinessMaterialService materials,
                             com.zwbd.agentnexus.sdui.orchestration.resource.DeploymentMaterialPreparationService materialPreparation) {
        this.deployments = deployments;
        this.runtime = runtime;
        this.runs = runs;
        this.materials = materials;
        this.materialPreparation = materialPreparation;
    }

    /** 一台设备的下发结果。 */
    public record DeviceResult(String deviceId, String role, String status, String error) {
    }

    /** 部署前预检：一台设备会被如何处理（{@code willDeploy} / {@code willSkip}），以及为什么。 */
    public record PreflightDevice(String deviceId,
                                  String role,
                                  boolean online,
                                  boolean willDeploy,
                                  String blockingReason) {
    }

    /** 部署前预检汇总：不改任何状态，只回答"现在部署会怎样"。 */
    public record PreflightResult(String deploymentId,
                                  List<PreflightDevice> devices,
                                  int deployable,
                                  int blocked,
                                  List<String> blocks) {
    }

    /**
     * 部署前预检（M9）：不签发 token、不下发、不更新状态，只报告每台设备**现在**部署会怎样。
     *
     * <p>它把 M8 部署里那些"会失败"的分支提前摊开，作为 M9 验收标准"部署前能拿到阻塞提示"的落点：
     * 离线设备会 {@code skipped}（R17 不下发）、校验不过会 {@code failed}、有冻结计划的才在范围里。
     * 预检与 {@link #deploy} 共享同一套判据，因此预检说"会跳过"的设备，真正部署时一定跳过——</p>
     * <p>两者之间唯一可能改变结论的是设备在线状态与部署记录本身的漂移，这正是"预检"而非"预执行"
     * 的边界：预检是只读的，可以放心反复调用。</p>
     */
    public boolean isOnline(String deviceId) {
        return runtime.isOnline(deviceId);
    }

    public PreflightResult preflight(String deploymentId) {
        Optional<DeploymentSnapshot> found = deployments.find(deploymentId);
        if (found.isEmpty() || !found.get().isActive()) {
            throw new IllegalArgumentException("找不到仍然生效的部署: " + deploymentId);
        }
        DeploymentSnapshot deployment = found.get();
        List<PreflightDevice> devices = new java.util.ArrayList<>();
        List<String> blocks = new java.util.ArrayList<>();
        int deployable = 0, blocked = 0;

        for (String deviceId : deployment.deviceIds()) {
            Optional<FrozenScenePlan> plan = deployment.planOf(deviceId);
            if (plan.isEmpty()) {
                continue;
            }
            DeviceRole role = roleOf(deployment, deviceId);
            boolean online;
            try {
                online = runtime.isOnline(deviceId);
            } catch (RuntimeException e) {
                String reason = failureMessage(e, "device_presence_check_failed");
                devices.add(new PreflightDevice(deviceId, role.id(), false, false, reason));
                blocks.add(deviceId + ": " + reason);
                blocked++;
                continue;
            }
            if (!online) {
                String reason = "device_offline";
                devices.add(new PreflightDevice(deviceId, role.id(), false, false, reason));
                blocks.add(deviceId + ": " + reason);
                blocked++;
                continue;
            }
            DeviceStatus deviceStatus = deployment.deviceStatuses().get(deviceId);
            if (deviceStatus != null && deviceStatus.hasActiveInstallLeaseAt(java.time.LocalDateTime.now())) {
                String reason = "deployment_install_in_progress";
                devices.add(new PreflightDevice(deviceId, role.id(), true, false, reason));
                blocks.add(deviceId + ": " + reason);
                blocked++;
                continue;
            }
            String capacityError = materials.readinessError(deployment.frozenPlans(), deployment.slotBindings(), deviceId);
            if (capacityError == null) capacityError = sceneCapacityError(deployment, deviceId, true);
            if (capacityError != null) {
                devices.add(new PreflightDevice(deviceId, role.id(), true, false, capacityError));
                blocks.add(deviceId + ": " + capacityError);
                blocked++;
                continue;
            }
            devices.add(new PreflightDevice(deviceId, role.id(), true, true, null));
            deployable++;
        }

        return new PreflightResult(deploymentId, devices, deployable, blocked, blocks);
    }

    /** 一次部署动作的汇总结果。 */
    public record DeployResult(String deploymentId,
                               Map<String, DeviceResult> devices,
                               int online,
                               int offline,
                               int succeeded,
                               int failed) {
    }

    public record UninstallDeviceResult(String deviceId, String role, String status, String error) { }

    public record UninstallResult(String deploymentId, int succeeded, int offline, int failed,
                                  List<UninstallDeviceResult> devices) { }

    /** Stop one frozen deployment and retry every device that has not confirmed reset. */
    public UninstallResult uninstall(String deploymentId) {
        return withDeviceLocks(deploymentId, null, () -> uninstallLocked(deploymentId));
    }

    /** Delete only after every planned device has confirmed uninstall. */
    public void delete(String deploymentId) {
        withDeviceLocks(deploymentId, null, () -> {
            DeploymentSnapshot deployment = deployments.find(deploymentId)
                    .orElseThrow(() -> new IllegalArgumentException("deployment not found: " + deploymentId));
            if (deployment.isActive() || deployment.deviceStatuses().values().stream()
                    .anyMatch(status -> !status.status().isUninstalled())) {
                uninstallLocked(deploymentId);
            }
            DeploymentSnapshot stopped = deployments.find(deploymentId)
                    .orElseThrow(() -> new IllegalArgumentException("deployment not found: " + deploymentId));
            List<String> notConfirmed = stopped.deviceStatuses().entrySet().stream()
                    .filter(entry -> !entry.getValue().status().isUninstalled())
                    .map(Map.Entry::getKey).toList();
            if (!notConfirmed.isEmpty()) {
                throw new IllegalStateException("部分设备尚未确认卸载，部署记录已保留以便重连清理: "
                        + String.join(",", notConfirmed));
            }
            deployments.delete(deploymentId);
            return null;
        });
    }

    /** Uninstall one device while retaining its frozen plan and the business deployment. */
    public UninstallResult uninstallDevice(String deploymentId, String deviceId) {
        return withDeviceLocks(deploymentId, deviceId, () -> {
            DeploymentSnapshot deployment = deployments.find(deploymentId)
                    .orElseThrow(() -> new IllegalArgumentException("deployment not found: " + deploymentId));
            if (!deployment.isActive() || deployment.planOf(deviceId).isEmpty())
                throw new IllegalArgumentException("device is not part of an active deployment: " + deviceId);
            DeviceStatus previous = deployment.deviceStatuses().get(deviceId);
            if (previous != null && previous.hasActiveInstallLeaseAt(java.time.LocalDateTime.now()))
                throw new IllegalArgumentException("deployment_install_in_progress");
            var audit = runs.begin(deployment.businessId(), deployment.id(), deviceId,
                    "__maintenance__", "maintenance:uninstall", java.util.UUID.randomUUID().toString());
            String outcome = "uninstalled";
            String error = null;
            try {
                if (runtime.isOnline(deviceId)) {
                    var reset = awaitReset(runtime.uninstallInstance(deviceId, deploymentId));
                    if (!reset.ok()) { outcome = "failed"; error = reset.error(); }
                    else {
                        List<DeploymentSnapshot> remaining = otherAppliedDeployments(deployment).getOrDefault(deviceId, List.of());
                        boolean restored = remaining.isEmpty() ? runtime.publishDeviceDefaultView(deviceId)
                                : restoreDevice(remaining.get(remaining.size() - 1).id(), deviceId).succeeded() == 1;
                        if (!restored) { outcome = "failed"; error = "实例卸载已确认，但剩余主业务页面恢复失败"; }
                    }
                } else {
                    runtime.deactivateBusiness(deviceId, deploymentId);
                    outcome = "pending";
                    error = "device_offline_uninstall_pending";
                }
            } catch (RuntimeException e) { outcome = "failed"; error = failureMessage(e, "reset_exception"); }
            DeviceDeploymentState state = switch (outcome) {
                case "uninstalled" -> DeviceDeploymentState.UNINSTALLED;
                case "pending" -> DeviceDeploymentState.UNINSTALL_PENDING;
                default -> DeviceDeploymentState.UNINSTALL_FAILED;
            };
            deployments.updateDeviceStatus(deploymentId, deviceId,
                    new DeviceStatus(state, error, outcome.equals("uninstalled") || previous == null
                            ? null : previous.appliedConfig()));
            runs.complete(audit.id(), deviceId, outcome.equals("failed") ? BusinessRunStore.STATUS_FAILED : BusinessRunStore.STATUS_PASSED,
                    outcome.equals("failed") ? 0 : null, outcome.equals("failed") ? "deployment.uninstall" : null,
                    error, List.of(new StepSummary(0, "deployment.uninstall", deviceId,
                            outcome.equals("uninstalled") ? "ok" : "failed", Map.of("execution", "terminal"), error)));
            return new UninstallResult(deploymentId, outcome.equals("uninstalled") ? 1 : 0,
                    outcome.equals("pending") ? 1 : 0, outcome.equals("failed") ? 1 : 0,
                    List.of(new UninstallDeviceResult(deviceId, roleOf(deployment, deviceId).id(), outcome, error)));
        });
    }

    private UninstallResult uninstallLocked(String deploymentId) {
        Optional<DeploymentSnapshot> original = deployments.find(deploymentId);
        if (original.isEmpty()) {
            throw new IllegalArgumentException("deployment not found: " + deploymentId);
        }
        DeploymentSnapshot stopped = deployments.beginUninstall(deploymentId)
                .orElseThrow(() -> new IllegalArgumentException("deployment not found: " + deploymentId));

        Map<String, List<DeploymentSnapshot>> otherApplied = otherAppliedDeployments(original.get());
        List<UninstallDeviceResult> results = new java.util.ArrayList<>();
        int succeeded = 0, offline = 0, failed = 0;
        for (String deviceId : stopped.deviceIds()) {
            var audit = runs.begin(stopped.businessId(), stopped.id(), deviceId,
                    "__maintenance__", "maintenance:uninstall", java.util.UUID.randomUUID().toString());
            try {
            DeviceStatus previous = stopped.deviceStatuses().get(deviceId);
            if (previous != null && previous.status().isUninstalled()) {
                results.add(new UninstallDeviceResult(deviceId, roleOf(stopped, deviceId).id(), "uninstalled", null));
                succeeded++;
                continue;
            }
            List<DeploymentSnapshot> remaining = otherApplied.getOrDefault(deviceId, List.of());
            DeploymentSnapshot other = remaining.isEmpty() ? null : remaining.get(remaining.size() - 1);
            boolean targetWasApplied = previous != null && previous.appliedConfig() != null;
            boolean uninstallConfirmed = targetWasApplied
                    && Boolean.TRUE.equals(previous.appliedConfig().get("uninstallConfirmed"));
            if (!uninstallConfirmed && other != null && (!targetWasApplied
                    || DeviceDeploymentSelection.compareApplied(other, original.get(), deviceId) > 0)) {
                String detail = "superseded_by:" + other.id();
                deployments.updateDeviceStatus(deploymentId, deviceId,
                        new DeviceStatus(DeviceDeploymentState.UNINSTALLED, detail, null));
                results.add(new UninstallDeviceResult(deviceId, roleOf(stopped, deviceId).id(), "uninstalled", null));
                succeeded++;
                continue;
            }
            boolean online;
            try {
                online = runtime.isOnline(deviceId);
            } catch (RuntimeException e) {
                String error = failureMessage(e, "device_presence_check_failed");
                deployments.updateDeviceStatus(deploymentId, deviceId,
                        new DeviceStatus(DeviceDeploymentState.UNINSTALL_FAILED, error,
                                previous == null ? null : previous.appliedConfig()));
                results.add(new UninstallDeviceResult(deviceId, roleOf(stopped, deviceId).id(), "failed", error));
                failed++;
                continue;
            }
            if (!online) {
                try {
                    if (!uninstallConfirmed) runtime.deactivateBusiness(deviceId, deploymentId);
                } catch (RuntimeException e) {
                    String error = failureMessage(e, "deactivation_failed");
                    deployments.updateDeviceStatus(deploymentId, deviceId,
                            new DeviceStatus(DeviceDeploymentState.UNINSTALL_FAILED, error,
                                    previous == null ? null : previous.appliedConfig()));
                    results.add(new UninstallDeviceResult(deviceId, roleOf(stopped, deviceId).id(), "failed", error));
                    failed++;
                    continue;
                }
                deployments.updateDeviceStatus(deploymentId, deviceId,
                        new DeviceStatus(DeviceDeploymentState.UNINSTALL_PENDING, "device_offline_uninstall_pending",
                                previous == null ? null : previous.appliedConfig()));
                results.add(new UninstallDeviceResult(deviceId, roleOf(stopped, deviceId).id(), "pending",
                        "device_offline_uninstall_pending"));
                offline++;
                continue;
            }

            DeploymentRuntimePort.ResetResult reset;
            try {
                reset = uninstallConfirmed ? new DeploymentRuntimePort.ResetResult(true, null)
                        : awaitReset(runtime.uninstallInstance(deviceId, deploymentId));
            } catch (RuntimeException e) {
                reset = new DeploymentRuntimePort.ResetResult(false, failureMessage(e, "reset_exception"));
            }
            if (!reset.ok()) {
                String error = reset.error() == null ? "business_projection_remove_failed" : reset.error();
                deployments.updateDeviceStatus(deploymentId, deviceId,
                        new DeviceStatus(DeviceDeploymentState.UNINSTALL_FAILED, error,
                                previous == null ? null : previous.appliedConfig()));
                results.add(new UninstallDeviceResult(deviceId, roleOf(stopped, deviceId).id(), "failed", error));
                failed++;
                continue;
            }
            Map<String, Object> resetProgress = new LinkedHashMap<>(
                    previous == null || previous.appliedConfig() == null ? Map.of() : previous.appliedConfig());
            resetProgress.put("uninstallConfirmed", true);
            // Persist the ACK before restoring the remaining primary instance.
            deployments.updateDeviceStatus(deploymentId, deviceId,
                    new DeviceStatus(DeviceDeploymentState.UNINSTALL_PENDING, null, resetProgress));
            boolean remainingBusinessRestored;
            try {
                if (remaining.isEmpty()) {
                    remainingBusinessRestored = runtime.publishDeviceDefaultView(deviceId);
                } else {
                    remainingBusinessRestored = true;
                    for (DeploymentSnapshot candidate : remaining) {
                        if (restoreDevice(candidate.id(), deviceId).succeeded() != 1) {
                            remainingBusinessRestored = false;
                            break;
                        }
                    }
                }
            } catch (RuntimeException e) {
                remainingBusinessRestored = false;
            }
            if (!remainingBusinessRestored) {
                String error = other == null ? "实例卸载已确认，但设备默认页下发失败"
                        : "实例卸载已确认，但剩余部署恢复失败: " + other.id();
                deployments.updateDeviceStatus(deploymentId, deviceId,
                        new DeviceStatus(DeviceDeploymentState.UNINSTALL_FAILED, error,
                                resetProgress));
                results.add(new UninstallDeviceResult(deviceId, roleOf(stopped, deviceId).id(), "failed", error));
                failed++;
                continue;
            }
            deployments.updateDeviceStatus(deploymentId, deviceId,
                    new DeviceStatus(DeviceDeploymentState.UNINSTALLED, null, null));
            results.add(new UninstallDeviceResult(deviceId, roleOf(stopped, deviceId).id(), "uninstalled", null));
            succeeded++;
            } finally {
                var outcome = results.stream().filter(item -> deviceId.equals(item.deviceId())).findFirst().orElse(null);
                if (audit != null) {
                    boolean ok = outcome != null && "uninstalled".equals(outcome.status());
                    String error = outcome == null ? "卸载被中断" : outcome.error();
                    runs.complete(audit.id(), deviceId, ok ? "passed" : "failed", ok ? null : 0,
                            ok ? null : "deployment.uninstall", error, java.util.List.of(
                            new StepSummary(0, "deployment.uninstall", deviceId,
                                    ok ? "ok" : "failed", Map.of("result", outcome == null ? "interrupted" : outcome.status()), error)));
                }
            }
        }
        return new UninstallResult(deploymentId, succeeded, offline, failed, List.copyOf(results));
    }

    private Map<String, List<DeploymentSnapshot>> otherAppliedDeployments(DeploymentSnapshot deployment) {
        Map<String, List<DeploymentSnapshot>> applied = new LinkedHashMap<>();
        for (DeploymentSnapshot candidate : deployments.active()) {
            if (candidate.id().equals(deployment.id())) {
                continue;
            }
            candidate.deviceStatuses().forEach((deviceId, status) -> {
                if (status.status().isUninstallState() || status.appliedConfig() == null) {
                    return;
                }
                applied.computeIfAbsent(deviceId, ignored -> new java.util.ArrayList<>()).add(candidate);
            });
        }
        applied.forEach((deviceId, items) -> items.sort((left, right) ->
                DeviceDeploymentSelection.compareInstallOrder(left, right, deviceId)));
        return applied;
    }

    public List<String> setDeviceBusinessOrder(String deviceId, List<String> instanceOrder) {
        if (deviceId == null || deviceId.isBlank()) throw new IllegalArgumentException("deviceId is required");
        if (instanceOrder == null || instanceOrder.isEmpty()
                || instanceOrder.stream().anyMatch(id -> id == null || id.isBlank())
                || new java.util.LinkedHashSet<>(instanceOrder).size() != instanceOrder.size()) {
            throw new IllegalArgumentException("instanceOrder must contain unique deployment ids");
        }
        int lockIndex = Math.floorMod(deviceId.hashCode(), maintenanceLocks.length);
        var lock = maintenanceLocks[lockIndex];
        lock.lock();
        try {
            List<DeploymentSnapshot> active = deployments.activeAppliedOfDevice(deviceId);
            java.util.Set<String> expected = active.stream().map(DeploymentSnapshot::id)
                    .collect(java.util.stream.Collectors.toSet());
            if (!expected.equals(new java.util.LinkedHashSet<>(instanceOrder))) {
                throw new IllegalArgumentException("instanceOrder must include every applied business exactly once");
            }
            if (!runtime.isOnline(deviceId)) throw new IllegalStateException("device_offline");
            String primaryId = instanceOrder.get(0);
            DeploymentRuntimePort.ResetResult applied = awaitReset(
                    runtime.setInstanceOrder(deviceId, primaryId, List.copyOf(instanceOrder)));
            if (!applied.ok()) throw new IllegalStateException(
                    applied.error() == null ? "business_order_projection_failed" : applied.error());
            Map<String, DeploymentSnapshot> byId = active.stream()
                    .collect(java.util.stream.Collectors.toMap(DeploymentSnapshot::id, item -> item));
            for (int index = 0; index < instanceOrder.size(); index++) {
                String deploymentId = instanceOrder.get(index);
                DeploymentSnapshot deployment = byId.get(deploymentId);
                DeviceStatus previous = deployment.deviceStatuses().get(deviceId);
                Map<String, Object> config = new LinkedHashMap<>(previous.appliedConfig());
                config.put("instanceOrder", index);
                deployments.updateDeviceStatus(deploymentId, deviceId,
                        new DeviceStatus(previous.status(), previous.error(), config));
            }
            DeploymentSnapshot primary = byId.get(primaryId);
            runtime.executeInitialization(primary, deviceId);
            return List.copyOf(instanceOrder);
        } finally {
            lock.unlock();
        }
    }

    public List<String> deviceBusinessOrder(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) return List.of();
        List<String> installOrder = deployments.activeAppliedOfDevice(deviceId).stream()
                .map(DeploymentSnapshot::id).collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new));
        java.util.Collections.reverse(installOrder);
        return List.copyOf(installOrder);
    }

    private DeploymentRuntimePort.ResetResult awaitReset(
            CompletableFuture<DeploymentRuntimePort.ResetResult> future) {
        try {
            if (future == null) {
                return new DeploymentRuntimePort.ResetResult(false, "reset_future_missing");
            }
            return future.get(30, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return new DeploymentRuntimePort.ResetResult(false, "timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new DeploymentRuntimePort.ResetResult(false, "interrupted");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            return new DeploymentRuntimePort.ResetResult(false,
                    cause.getMessage() == null ? "reset_exception" : cause.getMessage());
        }
    }

    private static String failureMessage(RuntimeException error, String fallback) {
        return error.getMessage() == null || error.getMessage().isBlank() ? fallback : error.getMessage();
    }

    /**
     * 把部署记录下发到它涉及的每台设备。
     *
     * <p>幂等：对同一台设备重复调用会重新下发同一份冻结计划（换新 token、推同一界面）。
     * 已装成功的设备再调一次是"重推"，不是错误——这正是"上线后手动重试"想要的语义。</p>
     */
    public DeployResult deploy(String deploymentId) {
        return deploySelected(deploymentId, null, "maintenance:install");
    }

    public DeployResult deployDevice(String deploymentId, String deviceId) {
        if (deviceId == null || deviceId.isBlank()) throw new IllegalArgumentException("设备不能为空");
        return deploySelected(deploymentId, deviceId, "maintenance:install");
    }

    public DeployResult restoreDevice(String deploymentId, String deviceId) {
        if (deviceId == null || deviceId.isBlank()) throw new IllegalArgumentException("设备不能为空");
        return deploySelected(deploymentId, deviceId, "maintenance:reconnect");
    }

    /** Finish a previously queued instance removal when its terminal reconnects. */
    public boolean finishPendingUninstall(String deploymentId, String deviceId) {
        return withDeviceLocks(deploymentId, deviceId, () -> {
            DeploymentSnapshot deployment = deployments.find(deploymentId).orElse(null);
            if (deployment == null) return false;
            DeviceStatus current = deployment.deviceStatuses().get(deviceId);
            if (current == null || current.status() != DeviceDeploymentState.UNINSTALL_PENDING) return false;
            DeploymentRuntimePort.ResetResult removed = awaitReset(runtime.uninstallInstance(deviceId, deploymentId));
            if (!removed.ok()) {
                deployments.updateDeviceStatus(deploymentId, deviceId,
                        new DeviceStatus(DeviceDeploymentState.UNINSTALL_FAILED, removed.error(), current.appliedConfig()));
                return false;
            }
            Map<String, Object> progress = new LinkedHashMap<>(
                    current.appliedConfig() == null ? Map.of() : current.appliedConfig());
            progress.put("uninstallConfirmed", true);
            deployments.updateDeviceStatus(deploymentId, deviceId,
                    new DeviceStatus(DeviceDeploymentState.UNINSTALL_PENDING, null, progress));
            List<DeploymentSnapshot> remaining = otherAppliedDeployments(deployment).getOrDefault(deviceId, List.of());
            boolean restored = remaining.isEmpty() ? runtime.publishDeviceDefaultView(deviceId)
                    : restoreDevice(remaining.get(remaining.size() - 1).id(), deviceId).succeeded() == 1;
            if (restored) {
                deployments.updateDeviceStatus(deploymentId, deviceId,
                        new DeviceStatus(DeviceDeploymentState.UNINSTALLED, null, null));
            }
            return restored;
        });
    }

    private DeployResult deploySelected(String deploymentId, String selectedDevice, String maintenanceSource) {
        return withDeviceLocks(deploymentId, selectedDevice,
                () -> deploySelectedLocked(deploymentId, selectedDevice, maintenanceSource));
    }

    private <T> T withDeviceLocks(String deploymentId, String selectedDevice, java.util.function.Supplier<T> work) {
        DeploymentSnapshot deployment = deployments.find(deploymentId)
                .orElseThrow(() -> new IllegalArgumentException("deployment not found: " + deploymentId));
        var deviceIds = selectedDevice == null ? deployment.deviceIds() : java.util.Set.of(selectedDevice);
        var locks = deviceIds.stream().mapToInt(device -> Math.floorMod(device.hashCode(), maintenanceLocks.length))
                .distinct().sorted().mapToObj(index -> maintenanceLocks[index]).toList();
        locks.forEach(java.util.concurrent.locks.ReentrantLock::lock);
        try {
            return work.get();
        } finally {
            for (int index = locks.size() - 1; index >= 0; index--) locks.get(index).unlock();
        }
    }

    private DeployResult deploySelectedLocked(String deploymentId, String selectedDevice, String maintenanceSource) {
        Optional<DeploymentSnapshot> found = deployments.find(deploymentId);
        if (found.isEmpty() || !found.get().isActive()) {
            throw new IllegalArgumentException("找不到仍然生效的部署: " + deploymentId);
        }
        DeploymentSnapshot deployment = found.get();
        if (selectedDevice != null && !deployment.deviceIds().contains(selectedDevice)) {
            throw new IllegalArgumentException("设备不属于该部署: " + selectedDevice);
        }
        Map<String, DeviceResult> results = new LinkedHashMap<>();
        int online = 0, offline = 0, succeeded = 0, failed = 0;

        for (String deviceId : deployment.deviceIds()) {
            if (selectedDevice != null && !selectedDevice.equals(deviceId)) continue;
            Optional<FrozenScenePlan> plan = deployment.planOf(deviceId);
            if (plan.isEmpty()) {
                // "被分到计划"是下发的依据；没有计划说明这台设备不在本次部署范围
                continue;
            }
            DeviceRole role = roleOf(deployment, deviceId);
            var audit = runs.begin(deployment.businessId(), deployment.id(), deviceId,
                    "__maintenance__", maintenanceSource, java.util.UUID.randomUUID().toString());
            try {
            try {
                // Claim the per-device install lease before checking presence. Otherwise an offline
                // retry could overwrite another install's INSTALLING state with SKIPPED.
                deployments.beginDeviceInstall(deploymentId, deviceId);
            } catch (IllegalStateException e) {
                String error = "deployment_install_in_progress".equals(e.getMessage())
                        ? "deployment_install_in_progress" : "deployment_inactive";
                results.put(deviceId, new DeviceResult(deviceId, role.id(), "failed", error));
                failed++;
                continue;
            }
            DeviceStatus previous = deployment.deviceStatuses().get(deviceId);
            // The snapshot was loaded before beginDeviceInstall reclaimed a stale lease.
            // Do not treat an interrupted INSTALLING attempt as an applied configuration.
            if (previous != null && previous.status() == DeviceDeploymentState.INSTALLING
                    && !previous.hasActiveInstallLeaseAt(java.time.LocalDateTime.now())) {
                previous = new DeviceStatus(DeviceDeploymentState.FAILED,
                        "previous_install_lease_expired", previous.appliedConfig());
            }
            boolean deviceOnline;
            try {
                deviceOnline = runtime.isOnline(deviceId);
            } catch (RuntimeException e) {
                String error = e.getMessage() == null || e.getMessage().isBlank()
                        ? "device_presence_check_failed" : e.getMessage();
                deployments.updateDeviceStatus(deploymentId, deviceId,
                        new DeviceStatus(DeviceDeploymentState.FAILED, error,
                                previous == null ? null : previous.appliedConfig()));
                log.warn("部署在线状态检查失败: deployment={}, device={}, error={}",
                        deploymentId, deviceId, error);
                results.put(deviceId, new DeviceResult(deviceId, role.id(), "failed", error));
                failed++;
                continue;
            }
            if (!deviceOnline) {
                deployments.updateDeviceStatus(deploymentId, deviceId,
                        new DeviceStatus(DeviceDeploymentState.SKIPPED, "device_offline",
                                previous == null ? null : previous.appliedConfig()));
                results.put(deviceId, new DeviceResult(deviceId, role.id(), "skipped", "device_offline"));
                offline++;
                continue;
            }

            DeviceResult result = deployDevice(deployment, deviceId, role, plan.get());
            results.put(deviceId, result);
            online++;
            if ("ok".equals(result.status())) {
                succeeded++;
            } else {
                failed++;
            }
            } finally {
                var outcome = results.get(deviceId);
                if (audit != null) {
                    boolean ok = outcome != null && "ok".equals(outcome.status());
                    String error = outcome == null ? "安装被中断" : outcome.error();
                    runs.complete(audit.id(), deviceId, ok ? "passed" : "failed", ok ? null : 0,
                            ok ? null : "deployment.install", error, java.util.List.of(
                            new StepSummary(0, "deployment.install", deviceId,
                                    ok ? "ok" : "failed", Map.of("result", outcome == null ? "interrupted" : outcome.status()), error)));
                }
            }
        }

        return new DeployResult(deploymentId, results, online, offline, succeeded, failed);
    }

    /** 下发单台设备。 */
    private DeviceResult deployDevice(DeploymentSnapshot deployment, String deviceId, DeviceRole role,
                                      FrozenScenePlan decoded) {
        DeviceStatus previous = deployment.deviceStatuses().get(deviceId);
        Map<String, Object> previouslyApplied = previous == null ? null : previous.appliedConfig();
        try {
            materialPreparation.prepareForInstall(deployment.frozenPlans(), deployment.slotBindings(), deviceId);
        } catch (RuntimeException error) {
            String message = error.getMessage() == null ? "素材准备失败，请重试部署" : error.getMessage();
            deployments.updateDeviceStatus(deployment.id(), deviceId,
                    new DeviceStatus(DeviceDeploymentState.FAILED, message, previouslyApplied));
            return new DeviceResult(deviceId, role.id(), "failed", message);
        }
        String capacityError = materials.readinessError(deployment.frozenPlans(), deployment.slotBindings(), deviceId);
        if (capacityError == null) capacityError = sceneCapacityError(deployment, deviceId, true);
        if (capacityError != null) {
            deployments.updateDeviceStatus(deployment.id(), deviceId,
                    new DeviceStatus(DeviceDeploymentState.FAILED, capacityError, previouslyApplied));
            return new DeviceResult(deviceId, role.id(), "failed", capacityError);
        }
        DeploymentRuntimePort.ApplyResult outcome;
        try {
            CompletableFuture<DeploymentRuntimePort.ApplyResult> applied =
                    runtime.apply(deviceId, decoded, deployment.id());
            outcome = await(applied);
        } catch (RuntimeException e) {
            String error = e.getMessage() == null ? "deployment_runtime_exception" : e.getMessage();
            deployments.updateDeviceStatus(deployment.id(), deviceId,
                    new DeviceStatus(DeviceDeploymentState.FAILED, error, previouslyApplied));
            log.warn("部署 runtime 调用异常: deployment={}, device={}, error={}",
                    deployment.id(), deviceId, error);
            return new DeviceResult(deviceId, role.id(), "failed", error);
        }
        if (!outcome.ok()) {
            String error = outcome.error() == null ? "business.scenes.replace 下发失败" : outcome.error();
            deployments.updateDeviceStatus(deployment.id(), deviceId,
                    new DeviceStatus(
                            DeviceDeploymentState.FAILED, error, previouslyApplied));
            log.warn("部署下发失败: deployment={}, device={}, error={}", deployment.id(), deviceId, error);
            return new DeviceResult(deviceId, role.id(), "failed", error);
        }

        Map<String, Object> persistedConfig = new LinkedHashMap<>(
                outcome.persistedConfig() == null ? Map.of() : outcome.persistedConfig());
        // The whole-device replacement ACK confirms the new snapshot and retires old ones together.
        deployments.updateDeviceStatus(deployment.id(), deviceId,
                new DeviceStatus(DeviceDeploymentState.OK, null, persistedConfig));
        Object replaced = persistedConfig.get("replacedDeploymentIds");
        if (replaced instanceof List<?> ids) for (Object id : ids) {
            if (!(id instanceof String oldId)) continue;
            deployments.updateDeviceStatus(oldId, deviceId,
                    new DeviceStatus(DeviceDeploymentState.UNINSTALLED, null, null));
            deployments.find(oldId).filter(old -> old.deviceStatuses().values().stream()
                    .allMatch(status -> status.status().isUninstalled())).ifPresent(old -> deployments.beginUninstall(old.id()));
        }
        List<String> configuredOrder = configuredPrimaryOrder(deviceId, deployment.id());
        if (!configuredOrder.isEmpty()) {
            DeploymentRuntimePort.ResetResult orderResult;
            try {
                orderResult = awaitReset(runtime.setInstanceOrder(deviceId, configuredOrder.get(0), configuredOrder));
            } catch (RuntimeException e) {
                orderResult = new DeploymentRuntimePort.ResetResult(false, failureMessage(e, "instance_order_failed"));
            }
            if (!orderResult.ok()) {
                String error = orderResult.error() == null ? "业务顺序投影下发失败" : orderResult.error();
                deployments.updateDeviceStatus(deployment.id(), deviceId,
                        new DeviceStatus(DeviceDeploymentState.FAILED, error, persistedConfig));
                log.warn("部署已安装但用户业务顺序恢复失败: deployment={}, device={}, order={}, error={}",
                        deployment.id(), deviceId, configuredOrder, error);
                return new DeviceResult(deviceId, role.id(), "failed", error);
            }
        }

        if (!configuredOrder.isEmpty()) persistConfiguredOrder(deviceId, deployment.id(), configuredOrder, persistedConfig);

        String primaryDeploymentId = configuredOrder.isEmpty() ? deployment.id() : configuredOrder.get(0);
        DeploymentSnapshot primaryDeployment = primaryDeploymentId.equals(deployment.id()) ? deployment
                : deployments.find(primaryDeploymentId).orElse(null);
        FrozenScenePlan primaryPlan = primaryDeployment == deployment ? decoded
                : primaryDeployment == null ? null : primaryDeployment.planOf(deviceId).orElse(null);
        if (primaryPlan == null) {
            String error = "configured_primary_plan_missing:" + primaryDeploymentId;
            deployments.updateDeviceStatus(deployment.id(), deviceId,
                    new DeviceStatus(DeviceDeploymentState.FAILED, error, persistedConfig));
            return new DeviceResult(deviceId, role.id(), "failed", error);
        }
        deployments.updateDeviceStatus(deployment.id(), deviceId,
                new DeviceStatus(
                        DeviceDeploymentState.OK, null, persistedConfig));
        if (deviceId.equals(deployment.slotBindings().local())
                || Boolean.TRUE.equals(deployment.businessSnapshot().get("mirror"))) {
            runtime.executeInitialization(deployment, deviceId);
        }
        if (!primaryDeploymentId.equals(deployment.id())) {
            runtime.executeInitialization(primaryDeployment, deviceId);
        }
        log.info("部署下发成功: deployment={}, primaryDeployment={}, device={}, role={}",
                deployment.id(), primaryDeploymentId, deviceId, role.id());
        return new DeviceResult(deviceId, role.id(), "ok", null);
    }

    private String sceneCapacityError(DeploymentSnapshot candidate, String deviceId,
                                      boolean ignoreSameBusinessDuringPreflight) {
        int requested = candidate.planOf(deviceId).map(plan -> plan.projectedSceneCount()).orElse(0);
        int occupied = deployments.activeAppliedOfDevice(deviceId).stream()
                .filter(installed -> !candidate.id().equals(installed.id()))
                .filter(installed -> !ignoreSameBusinessDuringPreflight
                        || !candidate.businessId().equals(installed.businessId()))
                .mapToInt(installed -> installed.planOf(deviceId)
                        .map(plan -> plan.projectedSceneCount()).orElse(0))
                .sum();
        if (occupied + requested <= SceneBudget.businessSceneLimit()) return null;
        return "scene_quota_exceeded: device uses " + (occupied + requested) + "/"
                + SceneBudget.DEVICE_SCENE_LIMIT + " scenes (installed=" + occupied
                + ", requested=" + requested + ", platform home=" + SceneBudget.PLATFORM_HOME_SCENES
                + ", business limit=" + SceneBudget.businessSceneLimit() + ")";
    }

    /** Returns the primary-first device order when an explicit user order has already been saved. */
    private List<String> configuredPrimaryOrder(String deviceId, String deploymentId) {
        List<DeploymentSnapshot> applied = deployments.activeAppliedOfDevice(deviceId);
        boolean hasExplicitOrder = applied.stream().anyMatch(item -> {
            Object value = item.appliedConfigOf(deviceId).map(config -> config.get("instanceOrder")).orElse(null);
            return value instanceof Number;
        });
        if (!hasExplicitOrder) return List.of();
        List<String> order = new java.util.ArrayList<>(applied.stream()
                .map(DeploymentSnapshot::id).toList());
        java.util.Collections.reverse(order);
        if (!order.contains(deploymentId)) order.add(deploymentId);
        return List.copyOf(order);
    }

    private void persistConfiguredOrder(String deviceId, String deploymentId, List<String> order,
                                        Map<String, Object> deploymentConfig) {
        for (int index = 0; index < order.size(); index++) {
            String orderedDeploymentId = order.get(index);
            if (orderedDeploymentId.equals(deploymentId)) {
                deploymentConfig.put("instanceOrder", index);
                continue;
            }
            DeploymentSnapshot existing = deployments.find(orderedDeploymentId)
                    .orElseThrow(() -> new IllegalStateException("ordered deployment not found: " + orderedDeploymentId));
            DeviceStatus previous = existing.deviceStatuses().get(deviceId);
            if (previous == null || previous.appliedConfig() == null) {
                throw new IllegalStateException("ordered deployment has no applied configuration: " + orderedDeploymentId);
            }
            Map<String, Object> config = new LinkedHashMap<>(previous.appliedConfig());
            config.put("instanceOrder", index);
            deployments.updateDeviceStatus(orderedDeploymentId, deviceId,
                    new DeviceStatus(previous.status(), previous.error(), config));
        }
    }

    /** 该设备在部署里扮演的槽位：本机 / 对端。 */
    private DeviceRole roleOf(DeploymentSnapshot deployment, String deviceId) {
        if (deviceId.equals(deployment.slotBindings().local())) {
            return DeviceRole.LOCAL;
        }
        return DeviceRole.TARGET;
    }

    private DeploymentRuntimePort.ApplyResult await(CompletableFuture<DeploymentRuntimePort.ApplyResult> future) {
        try {
            return future.get(30, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return new DeploymentRuntimePort.ApplyResult(false, "timeout", null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new DeploymentRuntimePort.ApplyResult(false, "interrupted", null);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return new DeploymentRuntimePort.ApplyResult(false, String.valueOf(cause.getMessage()), null);
        }
    }
}
