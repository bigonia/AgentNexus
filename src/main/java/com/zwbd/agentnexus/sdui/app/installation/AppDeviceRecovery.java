package com.zwbd.agentnexus.sdui.app.installation;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.orchestration.contract.DeviceDeploymentRecovery;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Replaces any previous terminal pack with the current unified installation projection. */
@Component
@RequiredArgsConstructor
public class AppDeviceRecovery implements DeviceDeploymentRecovery {
    private final DeviceTenantScope tenants;
    private final BusinessConfigService configs;

    @Override
    public boolean recover(String deviceId) {
        return tenants.callWith(deviceId, () -> configs.recoverProjection(deviceId).join().ok());
    }
}
