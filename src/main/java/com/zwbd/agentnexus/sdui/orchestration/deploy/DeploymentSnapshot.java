package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Immutable deployment facts frozen for runtime, management, and trigger processing. */
public record DeploymentSnapshot(String id, String businessId, long deploymentSerial, String status,
                                 DeviceBindings slotBindings,
                                 Map<String, Object> businessSnapshot,
                                 Map<String, FrozenScenePlan> frozenPlans,
                                 Map<String, DeviceStatus> deviceStatuses,
                                 LocalDateTime deployedAt, LocalDateTime stoppedAt) {

    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_STOPPED = "stopped";

    public DeploymentSnapshot(String id, String businessId, String status,
                              DeviceBindings slotBindings, Map<String, Object> businessSnapshot,
                              Map<String, FrozenScenePlan> frozenPlans, Map<String, DeviceStatus> deviceStatuses,
                              LocalDateTime deployedAt, LocalDateTime stoppedAt) {
        this(id, businessId, 1, status, slotBindings, businessSnapshot, frozenPlans, deviceStatuses, deployedAt, stoppedAt);
    }

    public DeploymentSnapshot {
        requireCanonicalText(id, "deployment id");
        requireCanonicalText(businessId, "deployment business id");
        if (deploymentSerial < 1) throw new IllegalArgumentException("deployment serial must be positive");
        if (!STATUS_ACTIVE.equals(status) && !STATUS_STOPPED.equals(status)) {
            throw new IllegalArgumentException("deployment status is not recognized: " + status);
        }
        slotBindings = slotBindings == null ? new DeviceBindings(null, null) : slotBindings;
        businessSnapshot = businessSnapshot == null ? Map.of() : Map.copyOf(businessSnapshot);
        frozenPlans = validatedPlans(slotBindings, frozenPlans);
        Set<String> boundDeviceIds = boundDeviceIds(slotBindings);
        deviceStatuses = validateDeviceFacts(deviceStatuses, boundDeviceIds, "device status");
    }

    /** Validate all caller-controlled facts before an adapter starts persistence. */
    public static void validateForCreation(String businessId,
                                           DeviceBindings slotBindings,
                                           Map<String, FrozenScenePlan> frozenPlans) {
        requireCanonicalText(businessId, "deployment business id");
        validatedPlans(slotBindings, frozenPlans);
    }

    public boolean isActive() {
        return STATUS_ACTIVE.equals(status);
    }

    public Optional<FrozenScenePlan> planOf(String deviceId) {
        return deviceId == null ? Optional.empty() : Optional.ofNullable(frozenPlans.get(deviceId));
    }

    /** Device IDs from the frozen assignment, plan, and status facts. */
    public Set<String> deviceIds() {
        Set<String> ids = new LinkedHashSet<>(frozenPlans.keySet());
        ids.addAll(deviceStatuses.keySet());
        if (slotBindings.local() != null) ids.add(slotBindings.local());
        ids.addAll(slotBindings.targets());
        return Set.copyOf(ids);
    }

    /** Actual device configuration snapshot, available only while the deployment is active. */
    public Optional<Map<String, Object>> appliedConfigOf(String deviceId) {
        if (!isActive() || deviceId == null) {
            return Optional.empty();
        }
        DeviceStatus status = deviceStatuses.get(deviceId);
        return status == null ? Optional.empty() : Optional.ofNullable(status.appliedConfig());
    }

    private static <T> Map<String, T> validateDeviceFacts(Map<String, T> facts,
                                                           Set<String> boundDeviceIds,
                                                           String factName) {
        if (facts == null || facts.isEmpty()) {
            return Map.of();
        }
        Map<String, T> copy = new LinkedHashMap<>();
        facts.forEach((deviceId, fact) -> {
            if (deviceId == null || deviceId.isBlank()) {
                throw new IllegalArgumentException("deployment " + factName + " key must be a non-empty device id");
            }
            if (!deviceId.equals(deviceId.strip())) {
                throw new IllegalArgumentException("deployment " + factName + " key is not normalized: " + deviceId);
            }
            if (!boundDeviceIds.contains(deviceId)) {
                throw new IllegalArgumentException("deployment " + factName
                        + " belongs to an unbound device: " + deviceId);
            }
            if (fact == null) {
                throw new IllegalArgumentException("deployment " + factName + " must not be null: " + deviceId);
            }
            copy.put(deviceId, fact);
        });
        return Map.copyOf(copy);
    }

    private static void requireCanonicalText(String value, String field) {
        if (value == null || value.isBlank() || !value.equals(value.strip())) {
            throw new IllegalArgumentException(field + " must be a non-empty canonical value");
        }
    }

    private static Map<String, FrozenScenePlan> validatedPlans(DeviceBindings slotBindings,
                                                               Map<String, FrozenScenePlan> frozenPlans) {
        if (slotBindings == null || slotBindings.local() == null || slotBindings.local().isBlank()) {
            throw new IllegalArgumentException("deployment must bind a local device");
        }
        Set<String> boundDeviceIds = boundDeviceIds(slotBindings);
        Map<String, FrozenScenePlan> validated = validateDeviceFacts(frozenPlans, boundDeviceIds, "frozen plan");
        if (!validated.keySet().equals(boundDeviceIds)) {
            Set<String> missingPlans = new LinkedHashSet<>(boundDeviceIds);
            missingPlans.removeAll(validated.keySet());
            throw new IllegalArgumentException("deployment is missing frozen plans for bound devices: "
                    + missingPlans);
        }
        return validated;
    }

    private static Set<String> boundDeviceIds(DeviceBindings slotBindings) {
        Set<String> ids = new LinkedHashSet<>();
        ids.add(slotBindings.local());
        ids.addAll(slotBindings.targets());
        return ids;
    }
}
