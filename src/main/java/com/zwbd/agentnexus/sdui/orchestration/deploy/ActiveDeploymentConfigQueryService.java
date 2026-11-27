package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.sdui.orchestration.contract.ActiveDeploymentConfigQuery;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.List;

/** Resolves the immutable configuration snapshot actually applied by the active deployment. */
@Service
public class ActiveDeploymentConfigQueryService implements ActiveDeploymentConfigQuery {

    private final BusinessDeploymentStore deployments;

    public ActiveDeploymentConfigQueryService(BusinessDeploymentStore deployments) {
        this.deployments = deployments;
    }

    @Override
    public List<Map<String, Object>> activeAppliedConfigsOf(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) return List.of();
        return deployments.activeAppliedOfDevice(deviceId).stream()
                .flatMap(deployment -> deployment.appliedConfigOf(deviceId).stream().map(config -> {
                    Map<String, Object> result = new java.util.LinkedHashMap<>(config);
                    result.put("deploymentId", deployment.id());
                    return Map.copyOf(result);
                })).toList();
    }
}
