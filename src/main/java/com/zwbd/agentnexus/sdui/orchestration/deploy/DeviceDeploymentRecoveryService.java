package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.DeviceDeploymentRecovery;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 重连和重启统一按冻结计划重新安装，仅处理本次上线的设备。 */
@Slf4j
@Service
public class DeviceDeploymentRecoveryService implements DeviceDeploymentRecovery {
    private final BusinessDeploymentStore deployments;
    private final DeploymentService deploymentService;

    public DeviceDeploymentRecoveryService(BusinessDeploymentStore deployments, DeploymentService deploymentService) {
        this.deployments = deployments;
        this.deploymentService = deploymentService;
    }

    @Override
    public boolean recover(String deviceId) {
        var pendingRemovals = deployments.pendingUninstallsOfDevice(deviceId);
        for (var deployment : pendingRemovals) {
            boolean removed = deploymentService.finishPendingUninstall(deployment.id(), deviceId);
            log.info("设备上线补做实例卸载完成: deployment={}, device={}, removed={}",
                    deployment.id(), deviceId, removed);
            if (!removed) return false;
        }
        var active = deployments.recoverableOfDevice(deviceId);
        if (active.isEmpty()) return false;
        boolean restored = true;
        for (var deployment : active) {
            var result = deploymentService.restoreDevice(deployment.id(), deviceId);
            boolean succeeded = result.succeeded() == 1;
            restored &= succeeded;
            log.info("设备上线恢复部署完成: deployment={}, device={}, result={}",
                    deployment.id(), deviceId, result);
        }
        return restored;
    }
}
