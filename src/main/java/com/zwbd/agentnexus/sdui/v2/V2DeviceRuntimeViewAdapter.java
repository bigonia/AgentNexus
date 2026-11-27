package com.zwbd.agentnexus.sdui.v2;

import com.zwbd.agentnexus.sdui.device.contract.DeviceRuntimeViewPort;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** Projects the v2 connection registry and capability negotiation into the device view port. */
@Component
@RequiredArgsConstructor
public class V2DeviceRuntimeViewAdapter implements DeviceRuntimeViewPort {

    private final CapabilityManagementQuery capabilities;

    @Override
    public RuntimeView viewOf(String deviceId) {
        CapabilityManagementQuery.SummaryProjection summary = capabilities.summary(deviceId);
        CapabilityManagementQuery.SyncProjection sync = capabilities.sync(deviceId);
        return new RuntimeView(
                summary.online(),
                Optional.ofNullable(summary.board()),
                summary.syncState(),
                summary.protocolVersion(),
                summary.schemaVersion(),
                summary.commandSchemaHash(),
                sync.businessAllowed(),
                summary,
                summary.surface());
    }
}
