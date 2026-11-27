package com.zwbd.agentnexus.sdui.orchestration.run;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Read-only execution history projections for product diagnostics. */
@Service
@RequiredArgsConstructor
public class BusinessRunQueryService {

    private final BusinessRunStore runs;

    public record DeploymentRuns(String deploymentId, int count, List<RunProjection> runs) { }

    public record DeploymentRunPage(String deploymentId, int page, int size, long totalElements, List<RunProjection> runs) { }

    public DeploymentRunPage pageOfDeployment(String deploymentId, int page, int size) {
        var result = runs.pageOfDeployment(deploymentId, page, size);
        return new DeploymentRunPage(deploymentId, result.page(), result.size(), result.totalElements(),
                result.items().stream().map(BusinessRunQueryService::project).toList());
    }

    public DeploymentRuns recentOfDeployment(String deploymentId, int limit) {
        var items = runs.recentOfDeployment(deploymentId, Math.min(Math.max(limit, 1), 200))
                .stream().map(BusinessRunQueryService::project).toList();
        return new DeploymentRuns(deploymentId, items.size(), items);
    }

    public record RecentRuns(String deviceId, int count, List<RunProjection> runs) { }

    public record RunProjection(String runId, String businessId, String deploymentId,
                                String deviceId, String flowKey, String triggerSource, String invocationId,
                                String status, boolean terminal, Integer stoppedAtIndex, String stoppedAtAction, String error,
                                List<StepSummary> stepSummaries,
                                String startedAt, String completedAt) { }

    public RecentRuns recentOfDevice(String deviceId, int requestedLimit) {
        List<RunProjection> items = runs.recentOfDevice(deviceId,
                        Math.min(Math.max(requestedLimit, 1), 200))
                .stream().map(BusinessRunQueryService::project).toList();
        return new RecentRuns(deviceId, items.size(), items);
    }

    public Optional<RunProjection> find(String runId) {
        return runs.find(runId).map(BusinessRunQueryService::project);
    }

    public Optional<RunProjection> findByInvocationId(String deviceId, String invocationId) {
        return runs.findByInvocationId(deviceId, invocationId).map(BusinessRunQueryService::project);
    }

    private static RunProjection project(BusinessRunStore.Run run) {
        return new RunProjection(run.id(), run.businessId(), run.deploymentId(),
                run.deviceId(), run.flowKey(), run.triggerSource(), run.invocationId(), run.status(), run.isTerminal(),
                run.stoppedAtIndex(), run.stoppedAtAction(), run.error(), run.stepSummaries(),
                run.startedAt() == null ? null : run.startedAt().toString(),
                run.completedAt() == null ? null : run.completedAt().toString());
    }
}
