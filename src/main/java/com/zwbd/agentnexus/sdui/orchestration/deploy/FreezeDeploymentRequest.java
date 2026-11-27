package com.zwbd.agentnexus.sdui.orchestration.deploy;

import java.util.List;

/** Optional device-slot bindings accepted when freezing a business definition. */
public record FreezeDeploymentRequest(Integer expectedRevision, String localDeviceId, List<String> targetDeviceIds) {
    public FreezeDeploymentRequest {
        targetDeviceIds = targetDeviceIds == null ? List.of() : List.copyOf(targetDeviceIds);
    }
}
