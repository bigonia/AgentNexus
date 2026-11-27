package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenPort;
import com.zwbd.agentnexus.sdui.orchestration.trigger.DeploymentFreezeService;
import com.zwbd.agentnexus.sdui.orchestration.trigger.FreezeOutcome;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Product application operations and response projections for a frozen deployment. */
@Service
@RequiredArgsConstructor
@Slf4j
public class DeploymentManagementService {

    public record DeployProjection(FreezeOutcome.Frozen deployment, InstallProjection installation) { }

    public record PreflightDeviceProjection(String deviceId, String role, boolean online,
                                            boolean willDeploy, String blockingReason) { }
    public record PreflightProjection(String deploymentId, int deployable, int blocked,
                                      List<String> blocks, List<PreflightDeviceProjection> devices) { }
    public record DeviceInstallProjection(String deviceId, String role, String status, String error) { }
    public record InstallProjection(String deploymentId, int online, int offline, int succeeded,
                                    int failed, List<DeviceInstallProjection> devices) { }
    public record UninstallProjection(String deploymentId, int succeeded, int offline, int failed,
                                      List<DeviceInstallProjection> devices) { }
    public record DeploymentLabelProjection(String businessName, long deploymentSerial) { }
    public record DeviceBusinessOrderProjection(String deviceId, String primaryInstanceId,
                                                List<String> instanceOrder,
                                                Map<String, DeploymentLabelProjection> instanceLabels) { }
    public record DeviceStatusProjection(DeviceDeploymentState status, String error, boolean online, boolean installing) { }
    public record DeploymentStatusProjection(String deploymentId, String businessId,
                                             String businessName, long deploymentSerial,
                                             String status, DeviceBindings slotBindings,
                                             Map<String, DeviceStatusProjection> deviceStatuses,
                                             List<String> deviceIds,
                                             java.time.LocalDateTime deployedAt,
                                             java.time.LocalDateTime stoppedAt) {
        @com.fasterxml.jackson.annotation.JsonProperty
        public String installationState() {
            if (!"active".equals(status)) return "stopped";
            if (deviceStatuses.values().stream().anyMatch(DeviceStatusProjection::installing)) return "installing";
            if (deviceStatuses.values().stream().anyMatch(device -> device.status() == DeviceDeploymentState.FAILED)) return "failed";
            long installed = deviceIds.stream().filter(id -> deviceStatuses.containsKey(id)
                    && deviceStatuses.get(id).status() == DeviceDeploymentState.OK).count();
            if (!deviceIds.isEmpty() && installed == deviceIds.size()) return "installed";
            return installed > 0 ? "partial" : "pending";
        }

        @com.fasterxml.jackson.annotation.JsonProperty
        public boolean ready() { return "installed".equals(installationState()); }

        @com.fasterxml.jackson.annotation.JsonProperty
        public String nextAction() {
            return switch (installationState()) {
                case "installed" -> "设备安装已确认，可以调用业务；active 仅表示部署记录有效";
                case "installing" -> "查询当前 deploymentId 的安装结果，不要新建部署";
                case "stopped" -> "部署已停止";
                default -> "先查询逐设备错误，再用 retry_deployment_install(deploymentId) 重试当前部署；不要更换 requestId 新建部署；凭据绑定此 deploymentId";
            };
        }
    }
    public record DeploymentBusinessSnapshotProjection(String deploymentId, String businessId,
                                                       boolean available,
                                                       boolean sourceAvailable,
                                                       boolean differsFromSource,
                                                       Map<String, Object> definition) { }
    public record DeploymentPageProjection(List<DeploymentStatusProjection> items, int page, int size,
                                           long totalElements) { }
    public record CredentialProjection(String deploymentId, String businessId, String deviceId,
                                       List<String> triggers, String endpoint, String credentialSource) { }
    public record CredentialExportProjection(String deploymentId, String businessId, String deviceId,
                                             List<String> triggers, String endpoint, String tenantId,
                                             String credential) { }

    private final DeploymentFreezeService freezeService;
    private final DeploymentService deploymentService;
    private final BusinessDeploymentStore deployments;
    private final BusinessDefinitionStore definitions;
    private final InteractionTokenPort tokens;
    private final java.util.concurrent.locks.ReentrantLock[] businessReplacementLocks =
            java.util.stream.IntStream.range(0, 128)
                    .mapToObj(ignored -> new java.util.concurrent.locks.ReentrantLock())
                    .toArray(java.util.concurrent.locks.ReentrantLock[]::new);

    public FreezeOutcome freeze(String businessId, String localDeviceId, List<String> targetDeviceIds) {
        return freezeService.freeze(businessId, localDeviceId, targetDeviceIds);
    }

    public FreezeOutcome freeze(String businessId, String localDeviceId, List<String> targetDeviceIds, int expectedRevision) {
        return freezeService.freeze(businessId, localDeviceId, targetDeviceIds, expectedRevision);
    }

    public PreflightProjection preflight(String deploymentId) {
        long startedAt = System.nanoTime();
        DeploymentService.PreflightResult result = deploymentService.preflight(deploymentId);
        List<PreflightDeviceProjection> devices = result.devices().stream().map(device ->
                new PreflightDeviceProjection(device.deviceId(), device.role(), device.online(),
                        device.willDeploy(), device.blockingReason())).toList();
        log.debug("部署状态检查完成: deployment={}, deployable={}, blocked={}, durationMs={}",
                deploymentId, result.deployable(), result.blocked(), elapsedMillis(startedAt));
        return new PreflightProjection(result.deploymentId(), result.deployable(), result.blocked(),
                result.blocks(), devices);
    }

    public InstallProjection installDevice(String deploymentId, String deviceId) {
        DeploymentSnapshot initial = deployments.find(deploymentId)
                .orElseThrow(() -> new IllegalArgumentException("deployment not found: " + deploymentId));
        return withBusinessLock(initial.businessId(), () -> {
            DeploymentSnapshot target = requireCurrentSnapshot(deploymentId);
            if (target.planOf(deviceId).isEmpty())
                throw new IllegalArgumentException("device is not part of an active deployment: " + deviceId);
            var result = deploymentService.deployDevice(deploymentId, deviceId);
            return new InstallProjection(result.deploymentId(), result.online(), result.offline(), result.succeeded(),
                    result.failed(), result.devices().values().stream().map(device -> new DeviceInstallProjection(
                            device.deviceId(), device.role(), device.status(), device.error())).toList());
        });
    }

    public InstallProjection install(String deploymentId) {
        DeploymentSnapshot initial = deployments.find(deploymentId)
                .orElseThrow(() -> new IllegalArgumentException("deployment not found: " + deploymentId));
        return withBusinessLock(initial.businessId(), () -> {
            long startedAt = System.nanoTime();
            DeploymentSnapshot target = requireCurrentSnapshot(deploymentId);
            List<DeviceInstallProjection> devices = new ArrayList<>();
            int online = 0, offline = 0, succeeded = 0, failed = 0;
            for (String deviceId : target.deviceIds()) {
                DeploymentService.DeployResult result = deploymentService.deployDevice(deploymentId, deviceId);
                DeviceInstallProjection device = result.devices().values().stream().findFirst()
                        .map(item -> new DeviceInstallProjection(item.deviceId(), item.role(), item.status(), item.error()))
                        .orElse(null);
                if (device != null) devices.add(device);
                online += result.online();
                offline += result.offline();
                succeeded += result.succeeded();
                failed += result.failed();
            }
            if (failed > 0 || offline > 0) {
                log.warn("部署安装部分失败: deployment={}, online={}, succeeded={}, offline={}, failed={}, durationMs={}",
                        deploymentId, online, succeeded, offline, failed, elapsedMillis(startedAt));
            } else {
                log.info("部署安装完成: deployment={}, online={}, succeeded={}, durationMs={}",
                        deploymentId, online, succeeded, elapsedMillis(startedAt));
            }
            return new InstallProjection(deploymentId, online, offline, succeeded, failed, List.copyOf(devices));
        });
    }

    private DeploymentSnapshot requireCurrentSnapshot(String deploymentId) {
        DeploymentSnapshot target = deployments.find(deploymentId)
                .orElseThrow(() -> new IllegalArgumentException("deployment not found: " + deploymentId));
        if (!target.isActive()) throw new IllegalArgumentException("deployment is not active: " + deploymentId);
        DeploymentSnapshot newest = deployments.active().stream()
                .filter(candidate -> candidate.businessId().equals(target.businessId()))
                .max(java.util.Comparator.comparing(DeploymentSnapshot::deployedAt,
                        java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder()))
                        .thenComparing(DeploymentSnapshot::id))
                .orElse(target);
        if (!newest.id().equals(target.id()))
            throw new IllegalArgumentException("deployment was superseded by a newer snapshot: " + newest.id());
        return target;
    }

    private <T> T withBusinessLock(String businessId, java.util.function.Supplier<T> operation) {
        int index = Math.floorMod(businessId.hashCode(), businessReplacementLocks.length);
        java.util.concurrent.locks.ReentrantLock lock = businessReplacementLocks[index];
        lock.lock();
        try {
            return operation.get();
        } finally {
            lock.unlock();
        }
    }

    public UninstallProjection uninstall(String deploymentId) {
        long startedAt = System.nanoTime();
        DeploymentService.UninstallResult result = deploymentService.uninstall(deploymentId);
        List<DeviceInstallProjection> devices = result.devices().stream().map(device ->
                new DeviceInstallProjection(device.deviceId(), device.role(), device.status(), device.error())).toList();
        if (result.failed() > 0 || result.offline() > 0) {
            log.warn("部署卸载部分失败: deployment={}, succeeded={}, offline={}, failed={}, durationMs={}",
                    deploymentId, result.succeeded(), result.offline(), result.failed(), elapsedMillis(startedAt));
        } else {
            log.info("部署卸载完成: deployment={}, succeeded={}, durationMs={}",
                    deploymentId, result.succeeded(), elapsedMillis(startedAt));
        }
        return new UninstallProjection(result.deploymentId(), result.succeeded(),
                result.offline(), result.failed(), devices);
    }

    public UninstallProjection uninstallDevice(String deploymentId, String deviceId) {
        var result = deploymentService.uninstallDevice(deploymentId, deviceId);
        return new UninstallProjection(result.deploymentId(), result.succeeded(), result.offline(), result.failed(),
                result.devices().stream().map(device -> new DeviceInstallProjection(device.deviceId(), device.role(), device.status(), device.error())).toList());
    }

    public DeviceBusinessOrderProjection deviceBusinessOrder(String deviceId) {
        List<String> order = deploymentService.deviceBusinessOrder(deviceId);
        return projectOrder(deviceId, order);
    }

    public DeviceBusinessOrderProjection setDeviceBusinessOrder(String deviceId, List<String> order) {
        List<String> applied = deploymentService.setDeviceBusinessOrder(deviceId, order);
        return projectOrder(deviceId, applied);
    }

    private DeviceBusinessOrderProjection projectOrder(String deviceId, List<String> order) {
        Map<String, DeploymentLabelProjection> labels = new java.util.LinkedHashMap<>();
        for (String id : order) deployments.find(id).ifPresent(deployment ->
                labels.put(id, new DeploymentLabelProjection(businessName(deployment.businessId(), deployment.businessSnapshot()), deployment.deploymentSerial())));
        return new DeviceBusinessOrderProjection(deviceId, order.isEmpty() ? null : order.get(0), order, Map.copyOf(labels));
    }

    private static long elapsedMillis(long startedAt) {
        return java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
    }

    public Optional<DeploymentStatusProjection> status(String deploymentId) {
        return deployments.find(deploymentId).map(this::projectStatus);
    }

    public Optional<DeploymentBusinessSnapshotProjection> businessSnapshot(String deploymentId) {
        return deployments.find(deploymentId).map(deployment -> {
            boolean available = !deployment.businessSnapshot().isEmpty();
            var source = definitions.find(deployment.businessId());
            boolean sourceAvailable = source.isPresent();
            boolean differsFromSource = available && sourceAvailable
                    && !normalizeJson(deployment.businessSnapshot()).equals(normalizeJson(
                    com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec.toMap(
                            source.get().definition())));
            return new DeploymentBusinessSnapshotProjection(deployment.id(), deployment.businessId(), available,
                    sourceAvailable, differsFromSource, deployment.businessSnapshot());
        });
    }

    private static Object normalizeJson(Object value) {
        if (value instanceof Map<?, ?> map) {
            java.util.Map<String, Object> normalized = new java.util.TreeMap<>();
            map.forEach((key, item) -> normalized.put(String.valueOf(key), normalizeJson(item)));
            return normalized;
        }
        if (value instanceof List<?> list) return list.stream().map(DeploymentManagementService::normalizeJson).toList();
        if (value instanceof Number number) {
            java.math.BigDecimal decimal = new java.math.BigDecimal(number.toString()).stripTrailingZeros();
            return decimal.signum() == 0 ? java.math.BigDecimal.ZERO : decimal;
        }
        return value;
    }

    public void delete(String deploymentId) { deploymentService.delete(deploymentId); }

    public DeploymentPageProjection recent(int page, int size) {
        return projectPage(deployments.recent(page, size));
    }

    public DeploymentPageProjection recentOfBusiness(String businessId, int page, int size) {
        return projectPage(deployments.recentOfBusiness(businessId, page, size));
    }

    private DeploymentPageProjection projectPage(BusinessDeploymentStore.DeploymentPage result) {
        return new DeploymentPageProjection(result.items().stream()
                .map(this::projectStatus).toList(),
                result.page(), result.size(), result.totalElements());
    }

    private DeploymentStatusProjection projectStatus(
            com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot deployment) {
        Map<String, DeviceStatusProjection> deviceStatuses = deployment.deviceStatuses().entrySet().stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey,
                        entry -> new DeviceStatusProjection(entry.getValue().status(), entry.getValue().error(), deploymentService.isOnline(entry.getKey()),
                                entry.getValue().hasActiveInstallLeaseAt(java.time.LocalDateTime.now()))));
        return new DeploymentStatusProjection(deployment.id(), deployment.businessId(),
                businessName(deployment.businessId(), deployment.businessSnapshot()), deployment.deploymentSerial(),
                deployment.status(), deployment.slotBindings(),
                deviceStatuses, List.copyOf(deployment.deviceIds()), deployment.deployedAt(), deployment.stoppedAt());
    }

    private String businessName(String businessId, Map<String, Object> snapshot) {
        Object name = snapshot == null ? null : snapshot.get("name");
        if (name instanceof String value && !value.isBlank()) return value;
        return definitions.find(businessId).map(stored -> stored.definition().name())
                .filter(value -> value != null && !value.isBlank()).orElse("未命名业务");
    }

    public Optional<CredentialProjection> credential(String deploymentId) {
        return deployments.find(deploymentId).map(deployment -> {
            return new CredentialProjection(deployment.id(), deployment.businessId(),
                    deployment.slotBindings().local(), externalTriggerNames(deployment),
                    "/api/v1/sdui/businesses/" + deployment.businessId() + "/triggers/{triggerName}",
                    "rotate-on-export");
        });
    }

    public Optional<CredentialExportProjection> exportCredential(String deploymentId) {
        var deployment = deployments.find(deploymentId).orElse(null);
        if (deployment == null) {
            return Optional.empty();
        }
        if (!deployment.isActive()) {
            throw new IllegalStateException("已停止的部署不能导出外部调用凭证");
        }
        String deviceId = deployment.slotBindings().local();
        List<String> triggers = externalTriggerNames(deployment);
        if (triggers.isEmpty()) {
            throw new IllegalStateException("此部署没有外部触发器");
        }
        String credential = tokens.rotateExternalCredential(deviceId, deployment.businessId(), deployment.id());
        return Optional.of(new CredentialExportProjection(deployment.id(), deployment.businessId(), deviceId,
                triggers, "/api/v1/sdui/businesses/" + deployment.businessId() + "/triggers/{triggerName}",
                GlobalContext.getUserId(), credential));
    }

    private List<String> externalTriggerNames(DeploymentSnapshot deployment) {
        List<String> names = new ArrayList<>();
        for (String deviceId : deployment.deviceIds()) {
            deployment.planOf(deviceId).ifPresent(plan -> {
                TriggerCatalog catalog = plan.triggers();
                names.addAll(catalog.externalRoutes().keySet());
            });
        }
        return names.stream().distinct().toList();
    }
}
