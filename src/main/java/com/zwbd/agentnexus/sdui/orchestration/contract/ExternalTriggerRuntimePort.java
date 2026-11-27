package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot;

import java.util.Map;

/** Runtime action required to make an accepted external trigger execute on its deployed device. */
public interface ExternalTriggerRuntimePort {

    Result trigger(DeploymentSnapshot deployment, String deviceId, String flowKey,
                   String runId, String invocationId, Map<String, Object> values);

    record Result(boolean accepted, String error) { }
}
