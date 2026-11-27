package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerEntry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** Read-only runtime projection for AI and external consumers, based only on successfully installed snapshots. */
@Service
@RequiredArgsConstructor
public class BusinessUsageQueryService {

    public record AppProjection(String businessId, String name, String description, List<String> deviceIds,
                                LocalDateTime latestDeploymentAt) { }
    public record TriggerValue(String name, String type, String description, boolean required) { }
    public record TriggerProjection(String name, String flowKey, List<TriggerValue> values) { }
    public record InstanceProjection(String businessId, String name,
                                     String deploymentId, String deviceId, boolean online,
                                     List<String> targets, Map<String, Object> definition,
                                     List<TriggerProjection> triggers) { }
    public record ExportInstance(String deviceId, String method, String endpoint,
                                 String resultMethod, String resultEndpoint,
                                 String credential, List<TriggerProjection> triggers) { }
    public record ExportProjection(String businessId, String name, String description, String tenantId,
                                   String authentication, String instructions,
                                   List<ExportInstance> instances) { }

    private final BusinessDeploymentStore deployments;
    private final DeploymentRuntimePort runtime;

    /** Lists app/device pairs that have an active deployment actually applied to the local device. */
    public List<AppProjection> applications() {
        Map<String, List<InstalledInstance>> byBusiness = new TreeMap<>();
        for (DeploymentSnapshot deployment : deployments.active()) {
            installedLocal(deployment).ifPresent(deviceId -> byBusiness
                    .computeIfAbsent(deployment.businessId(), ignored -> new ArrayList<>())
                    .add(new InstalledInstance(deployment, deviceId)));
        }

        List<AppProjection> result = new ArrayList<>();
        byBusiness.forEach((businessId, candidates) -> {
            Map<String, InstalledInstance> latestByDevice = latestByDevice(candidates);
            if (latestByDevice.isEmpty()) {
                return;
            }
            InstalledInstance latest = latestByDevice.values().stream()
                    .max(Comparator.comparing(value -> value.deployment().deployedAt(),
                            Comparator.nullsFirst(Comparator.naturalOrder())))
                    .orElseThrow();
            Optional<com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition> deployed =
                    definitionOf(latest.deployment());
            if (deployed.isEmpty()) {
                return;
            }
            result.add(new AppProjection(businessId, deployed.get().name(), deployed.get().description(),
                    List.copyOf(latestByDevice.keySet()), latest.deployment().deployedAt()));
        });
        return List.copyOf(result);
    }

    /** Resolves the latest successfully installed frozen version for this app's local device instance. */
    public Optional<InstanceProjection> instance(String businessId, String deviceId) {
        if (businessId == null || businessId.isBlank() || deviceId == null || deviceId.isBlank()) {
            return Optional.empty();
        }
        InstalledInstance selected = deployments.active().stream()
                .filter(deployment -> businessId.equals(deployment.businessId()))
                .filter(deployment -> deviceId.equals(deployment.slotBindings().local()))
                .filter(deployment -> installedOn(deployment, deviceId))
                .sorted(Comparator.comparing(DeploymentSnapshot::deployedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .map(deployment -> new InstalledInstance(deployment, deviceId))
                .findFirst().orElse(null);
        if (selected == null) {
            return Optional.empty();
        }

        DeploymentSnapshot deployment = selected.deployment();
        return definitionOf(deployment).flatMap(definition ->
                deployment.planOf(deviceId).map(plan -> project(deployment, deviceId, definition, plan)));
    }

    /** Builds a static integration template; credentials are intentionally blank and never recoverable here. */
    public Optional<ExportProjection> export(String businessId) {
        Map<String, InstalledInstance> selected = latestByDevice(deployments.active().stream()
                .filter(deployment -> deployment.businessId().equals(businessId))
                .filter(deployment -> installedLocal(deployment).isPresent())
                .map(deployment -> new InstalledInstance(deployment, deployment.slotBindings().local()))
                .toList());
        if (selected.isEmpty()) return Optional.empty();
        var latest = selected.values().stream().max(Comparator.comparing(
                item -> item.deployment().deployedAt(), Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElseThrow().deployment();
        return Optional.of(exportProjection(latest, selected.values().stream()
                .map(item -> exportInstance(item.deployment(), item.deviceId())).toList()));
    }

    /** Integration contracts come from frozen plans; the full editor definition is not required. */
    public Optional<ExportProjection> exportDeployment(String deploymentId) {
        return deployments.find(deploymentId).map(deployment -> {
            if (!deployment.isActive()) throw new IllegalStateException("已停止的部署不能导出集成模板");
            var instance = exportInstance(deployment, deployment.slotBindings().local());
            if (instance.triggers().isEmpty()) throw new IllegalStateException("此部署没有外部触发器");
            return exportProjection(deployment, List.of(instance));
        });
    }

    private ExportInstance exportInstance(DeploymentSnapshot deployment, String deviceId) {
        var plan = deployment.planOf(deviceId)
                .orElseThrow(() -> new IllegalStateException("部署缺少本机执行计划，请重新部署业务"));
        return new ExportInstance(deviceId, "POST",
                "/api/v1/sdui/businesses/" + deployment.businessId() + "/triggers/{triggerName}", "GET",
                "/api/v1/sdui/runs/{runId}", "", triggerProjections(plan));
    }

    private ExportProjection exportProjection(DeploymentSnapshot deployment, List<ExportInstance> instances) {
        Object name = deployment.businessSnapshot().get("name");
        Object description = deployment.businessSnapshot().get("description");
        return new ExportProjection(deployment.businessId(),
                name instanceof String text && !text.isBlank() ? text : deployment.businessId(),
                description instanceof String text ? text : "", GlobalContext.getUserId(), "EXTERNAL",
                "Fill credential from this deployment's credential export response. "
                + "Send X-Space-Id with tenantId, and send {credential, values} as JSON. "
                + "The device must finish installation before executing terminal actions. "
                + "Use Idempotency-Key for retries and query resultEndpoint with runId for running invocations.",
                instances);
    }

    private List<TriggerProjection> triggerProjections(FrozenScenePlan plan) {
        return plan.triggers().entries().stream()
                .filter(TriggerEntry::isExternal)
                .map(entry -> new TriggerProjection(entry.name(), entry.flowKey(), entry.values().entrySet().stream()
                        .map(value -> new TriggerValue(value.getKey(), value.getValue() == null
                                ? null : value.getValue().id(), entry.valueDescriptions().get(value.getKey()), true)).toList()))
                .toList();
    }

    private InstanceProjection project(DeploymentSnapshot deployment, String deviceId,
                                       com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition definition,
                                       FrozenScenePlan plan) {
        Map<String, Object> projected = new LinkedHashMap<>(BusinessDefinitionCodec.toMap(definition));
        projected.remove("devices");
        projected.remove("mirror");
        projected.put("device", deviceId);
        projected.put("targets", deployment.slotBindings().targets());
        removeContinuationMechanics(projected);

        List<TriggerProjection> triggers = triggerProjections(plan);
        return new InstanceProjection(deployment.businessId(), definition.name(),
                deployment.id(), deviceId, runtime.isOnline(deviceId),
                deployment.slotBindings().targets(),
                Map.copyOf(projected), triggers);
    }

    private static Optional<com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition> definitionOf(
            DeploymentSnapshot deployment) {
        if (deployment.businessSnapshot().isEmpty()) return Optional.empty();
        try {
            return Optional.of(BusinessDefinitionCodec.fromMap(deployment.businessSnapshot()));
        } catch (RuntimeException invalidSnapshot) {
            return Optional.empty();
        }
    }

    @SuppressWarnings("unchecked")
    private static void removeContinuationMechanics(Map<String, Object> definition) {
        Object rawFlows = definition.get("flows");
        if (!(rawFlows instanceof List<?> flows)) {
            return;
        }
        for (Object rawFlow : flows) {
            if (!(rawFlow instanceof Map<?, ?> rawFlowMap)) {
                continue;
            }
            Object rawSteps = rawFlowMap.get("steps");
            if (rawSteps instanceof List<?> steps) {
                ((List<Object>) steps).removeIf(rawStep -> rawStep instanceof Map<?, ?> step
                        && "platform.callback".equals(step.get("action")));
            }
        }
    }

    private static Optional<String> installedLocal(DeploymentSnapshot deployment) {
        String localDevice = deployment.slotBindings().local();
        return installedOn(deployment, localDevice) ? Optional.of(localDevice) : Optional.empty();
    }

    private static boolean installedOn(DeploymentSnapshot deployment, String deviceId) {
        DeviceStatus status = deployment.deviceStatuses().get(deviceId);
        return deployment.isActive() && status != null && status.status() == DeviceDeploymentState.OK
                && status.appliedConfig() != null;
    }

    private static Map<String, InstalledInstance> latestByDevice(List<InstalledInstance> candidates) {
        Map<String, InstalledInstance> latest = new LinkedHashMap<>();
        candidates.stream()
                .sorted(Comparator.comparing(value -> value.deployment().deployedAt(),
                        Comparator.nullsFirst(Comparator.naturalOrder())))
                .forEach(value -> latest.put(value.deviceId(), value));
        return latest;
    }

    private record InstalledInstance(DeploymentSnapshot deployment, String deviceId) { }
}
