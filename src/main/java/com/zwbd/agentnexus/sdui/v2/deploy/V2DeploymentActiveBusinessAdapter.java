package com.zwbd.agentnexus.sdui.v2.deploy;

import com.zwbd.agentnexus.sdui.orchestration.contract.ActiveDeploymentConfigQuery;
import com.zwbd.agentnexus.sdui.v2.business.ActiveBusinessSource;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import org.springframework.stereotype.Component;

import java.util.List;

/** Restores the v2 active configuration from orchestration's applied deployment snapshot. */
@Component
public class V2DeploymentActiveBusinessAdapter implements ActiveBusinessSource {

    private final ActiveDeploymentConfigQuery appliedConfigs;

    public V2DeploymentActiveBusinessAdapter(ActiveDeploymentConfigQuery appliedConfigs) {
        this.appliedConfigs = appliedConfigs;
    }

    @Override
    public List<ActiveInstance> activeConfigsOf(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return List.of();
        }
        return appliedConfigs.activeAppliedConfigsOf(deviceId).stream()
                .map(persisted -> new ActiveInstance(String.valueOf(persisted.get("deploymentId")),
                        BusinessConfig.fromPersisted(deviceId, persisted)))
                .filter(instance -> !instance.config().hasNoScenes()).toList();
    }
}
