package com.zwbd.agentnexus.sdui.orchestration.deploy;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Comparator;
import java.util.Optional;

/** Select device ownership by acknowledged configuration, rather than draft creation order. */
public final class DeviceDeploymentSelection {

    private DeviceDeploymentSelection() { }

    public static boolean hasAppliedConfig(DeploymentSnapshot deployment, String deviceId) {
        DeviceStatus status = deployment.deviceStatuses().get(deviceId);
        return status != null && !status.status().isUninstallState() && status.appliedConfig() != null;
    }

    public static int compareApplied(DeploymentSnapshot left, DeploymentSnapshot right, String deviceId) {
        int order = appliedAt(left, deviceId).compareTo(appliedAt(right, deviceId));
        return order != 0 ? order : left.id().compareTo(right.id());
    }

    /** Install low-priority instances first so the configured primary is restored last. */
    public static int compareInstallOrder(DeploymentSnapshot left, DeploymentSnapshot right, String deviceId) {
        Integer leftOrder = configuredOrder(left, deviceId);
        Integer rightOrder = configuredOrder(right, deviceId);
        if (leftOrder != null && rightOrder != null && !leftOrder.equals(rightOrder)) {
            return Integer.compare(rightOrder, leftOrder);
        }
        // A newly installed instance has no explicit order yet. Keep it below a user's existing
        // explicit selection; when no explicit selection exists, deployment time remains the default.
        if (leftOrder != null && rightOrder == null) return 1;
        if (leftOrder == null && rightOrder != null) return -1;
        return compareApplied(left, right, deviceId);
    }

    private static Integer configuredOrder(DeploymentSnapshot deployment, String deviceId) {
        DeviceStatus status = deployment.deviceStatuses().get(deviceId);
        Object raw = status == null || status.appliedConfig() == null
                ? null : status.appliedConfig().get("instanceOrder");
        return raw instanceof Number number ? number.intValue() : null;
    }

    public static Optional<DeploymentSnapshot> latestApplied(Collection<DeploymentSnapshot> deployments,
                                                               String deviceId) {
        return deployments.stream().filter(DeploymentSnapshot::isActive)
                .filter(deployment -> hasAppliedConfig(deployment, deviceId))
                .max((left, right) -> compareInstallOrder(left, right, deviceId));
    }

    public static Optional<DeploymentSnapshot> recoverable(Collection<DeploymentSnapshot> deployments,
                                                             String deviceId) {
        Optional<DeploymentSnapshot> applied = latestApplied(deployments, deviceId);
        if (applied.isPresent()) return applied;
        return deployments.stream().filter(DeploymentSnapshot::isActive)
                .filter(deployment -> deployment.planOf(deviceId).isPresent())
                .max(Comparator.comparing(DeploymentSnapshot::deployedAt,
                        Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(DeploymentSnapshot::id));
    }

    private static Instant appliedAt(DeploymentSnapshot deployment, String deviceId) {
        DeviceStatus status = deployment.deviceStatuses().get(deviceId);
        if (status != null && status.appliedConfig() != null
                && status.appliedConfig().get("appliedAt") instanceof String value) {
            return Instant.parse(value);
        }
        return deployment.deployedAt() == null ? Instant.MIN
                : deployment.deployedAt().atZone(ZoneId.systemDefault()).toInstant();
    }
}
