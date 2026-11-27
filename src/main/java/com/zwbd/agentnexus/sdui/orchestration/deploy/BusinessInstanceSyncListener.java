package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.v2.business.BusinessInstanceSyncEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** Persists device confirmation of a frozen deployment snapshot after reconnect. */
@Component
@Slf4j
public class BusinessInstanceSyncListener {

    private final BusinessDeploymentStore deployments;

    public BusinessInstanceSyncListener(BusinessDeploymentStore deployments) {
        this.deployments = deployments;
    }

    @EventListener
    public void onInstanceSync(BusinessInstanceSyncEvent event) {
        try {
            deployments.updateDeviceSyncStatus(event.deploymentId(), event.deviceId(),
                    event.confirmed() ? DeviceDeploymentState.OK : DeviceDeploymentState.FAILED,
                    event.error());
        } catch (RuntimeException error) {
            log.warn("无法持久化设备重连部署状态: deployment={}, device={}, error={}",
                    event.deploymentId(), event.deviceId(), error.getMessage());
        }
    }
}
