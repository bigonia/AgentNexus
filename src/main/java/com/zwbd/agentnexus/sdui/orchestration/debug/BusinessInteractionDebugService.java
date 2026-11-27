package com.zwbd.agentnexus.sdui.orchestration.debug;

import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot;
import com.zwbd.agentnexus.sdui.orchestration.runtime.FlowRuntimeService;
import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

/** Diagnostic use case for directly continuing a flow from an active frozen deployment. */
@Service
@RequiredArgsConstructor
public class BusinessInteractionDebugService {

    private final FlowRuntimeService flowRuntime;
    private final BusinessDeploymentStore deployments;

    public Result continueFlow(ContinueRequest request) {
        String deploymentId = text(request.deploymentId());
        String deviceId = text(request.deviceId());
        String flowKey = text(request.flowKey());
        if (deploymentId == null || deviceId == null || flowKey == null) {
            return new Result(Status.INVALID_REQUEST, null,
                    "deploymentId / deviceId / flowKey 都是必填");
        }
        DeploymentSnapshot deployment = deployments.find(deploymentId).orElse(null);
        if (deployment == null || !deployment.isActive()) {
            return new Result(Status.DEPLOYMENT_NOT_ACTIVE, null, "找不到活动部署: " + deploymentId);
        }

        Map<String, Object> initialValues = request.initialValues() == null
                ? Map.of() : request.initialValues();
        FlowRuntimeService.FlowContext context = new FlowRuntimeService.FlowContext(
                deviceId, deployment, flowKey, null, initialValues, null, null);
        FlowRuntimeService.FlowOutcome outcome = flowRuntime.continueFlow(context);
        ContinuationData data = new ContinuationData(deviceId, flowKey, deploymentId, outcome.status(),
                outcome.stoppedAtIndex(), outcome.error(), outcome.stepSummaries());
        return new Result(Status.COMPLETED, data, null);
    }

    private static String text(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return raw.trim();
    }

    public record ContinueRequest(String deploymentId, String deviceId, String flowKey,
                                  Map<String, Object> initialValues) { }

    public record ContinuationData(String deviceId, String flowKey, String deploymentId, String status,
                                   Integer stoppedAtIndex, String error,
                                   java.util.List<StepSummary> stepSummaries) { }

    public record Result(Status status, ContinuationData data, String error) { }

    public enum Status {
        INVALID_REQUEST,
        DEPLOYMENT_NOT_ACTIVE,
        COMPLETED
    }
}
