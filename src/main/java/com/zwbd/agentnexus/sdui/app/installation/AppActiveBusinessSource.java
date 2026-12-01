package com.zwbd.agentnexus.sdui.app.installation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.business.ActiveBusinessSource;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/** The only persistent source of active terminal installations. */
@Component
@RequiredArgsConstructor
public class AppActiveBusinessSource implements ActiveBusinessSource {
    private final AppInstallationStore installations;
    private final DeviceTenantScope tenants;
    private final ObjectMapper mapper;

    @Override
    public List<ActiveInstance> activeConfigsOf(String deviceId) {
        return tenants.callWith(deviceId, () -> installations.activeForDevice(GlobalContext.getUserId(), deviceId).stream()
                .map(app -> new ActiveInstance(app.id(), BusinessConfig.fromPersisted(deviceId,
                        mapper.convertValue(app.projection().path("config"), Map.class)))).toList());
    }
}
