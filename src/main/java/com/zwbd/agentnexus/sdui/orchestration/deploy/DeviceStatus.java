package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.zwbd.agentnexus.sdui.orchestration.json.JsonValues;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Map;

/** Frozen outcome and optional applied configuration for one deployed device. */
public record DeviceStatus(DeviceDeploymentState status, String error,
                           @JsonInclude(JsonInclude.Include.NON_NULL) Map<String, Object> appliedConfig,
                           @JsonInclude(JsonInclude.Include.NON_NULL) LocalDateTime installStartedAt) {

    /** Deployment calls have bounded request waits; this also lets retries recover process-crash leases. */
    public static final Duration INSTALL_LEASE_TIMEOUT = Duration.ofMinutes(2);

    public DeviceStatus(DeviceDeploymentState status, String error, Map<String, Object> appliedConfig) {
        this(status, error, appliedConfig,
                status == DeviceDeploymentState.INSTALLING ? LocalDateTime.now() : null);
    }

    public DeviceStatus {
        if (status == null) {
            throw new IllegalArgumentException("device deployment status is required");
        }
        appliedConfig = appliedConfig == null ? null : JsonValues.immutableObject(appliedConfig);
    }

    public boolean hasActiveInstallLeaseAt(LocalDateTime now) {
        return status == DeviceDeploymentState.INSTALLING && installStartedAt != null
                && installStartedAt.plus(INSTALL_LEASE_TIMEOUT).isAfter(now);
    }
}
