package com.zwbd.agentnexus.sdui.orchestration.contract;

import java.util.Map;
import java.util.List;

/** Read-only query for the applied configuration snapshot that should be restored to a device. */
public interface ActiveDeploymentConfigQuery {
    List<Map<String, Object>> activeAppliedConfigsOf(String deviceId);
}
