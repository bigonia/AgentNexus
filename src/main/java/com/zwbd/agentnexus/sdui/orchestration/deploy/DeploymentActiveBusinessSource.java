package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.sdui.orchestration.store.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.v2.business.ActiveBusinessSource;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** 从仍生效的部署记录恢复设备实际收到的配置与 token。 */
@Component
public class DeploymentActiveBusinessSource implements ActiveBusinessSource {

    private final BusinessDeploymentStore deployments;

    public DeploymentActiveBusinessSource(BusinessDeploymentStore deployments) {
        this.deployments = deployments;
    }

    @Override
    public Optional<BusinessConfig> activeConfigOf(String deviceId) {
        if (deviceId == null || deviceId.isBlank()) {
            return Optional.empty();
        }
        return deployments.activeOfDevice(deviceId)
                .flatMap(deployment -> deployment.appliedConfigOf(deviceId))
                .map(persisted -> BusinessConfig.fromPersisted(deviceId, persisted))
                .filter(config -> !config.hasNoScenes());
    }
}
