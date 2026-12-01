package com.zwbd.agentnexus.sdui.v2.deploy;

import com.zwbd.agentnexus.sdui.orchestration.contract.ActiveDeploymentConfigQuery;
import com.zwbd.agentnexus.sdui.v2.business.ActiveBusinessSource;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import org.springframework.stereotype.Component;

import java.util.List;

/** Restores the v2 active configuration from orchestration's applied deployment snapshot. */
public class V2DeploymentActiveBusinessAdapter implements ActiveBusinessSource {

    private final ActiveDeploymentConfigQuery appliedConfigs;
    private com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore apps;
    private com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenants;
    private com.fasterxml.jackson.databind.ObjectMapper mapper;

    @org.springframework.beans.factory.annotation.Autowired
    public void setApps(com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore apps,
                        com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenants,
                        com.fasterxml.jackson.databind.ObjectMapper mapper) {
        this.apps = apps;
        this.tenants = tenants;
        this.mapper = mapper;
    }

    public V2DeploymentActiveBusinessAdapter(ActiveDeploymentConfigQuery appliedConfigs) {
        this.appliedConfigs = appliedConfigs;
    }

    @Override
    public List<ActiveInstance> activeConfigsOf(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return List.of();
        }
        var result = new java.util.ArrayList<>(appliedConfigs.activeAppliedConfigsOf(deviceId).stream()
                .map(persisted -> new ActiveInstance(String.valueOf(persisted.get("deploymentId")),
                        BusinessConfig.fromPersisted(deviceId, persisted)))
                .filter(instance -> !instance.config().isEmpty()).toList());
        if (apps != null) tenants.runWith(deviceId, () -> apps.activeForDevice(
                com.zwbd.agentnexus.common.web.GlobalContext.getUserId(), deviceId).forEach(app -> {
            @SuppressWarnings("unchecked")
            var persisted = mapper.convertValue(app.projection().path("config"), java.util.Map.class);
            result.add(new ActiveInstance(app.id(), BusinessConfig.fromPersisted(deviceId, persisted)));
        }));
        return result;
    }
}
