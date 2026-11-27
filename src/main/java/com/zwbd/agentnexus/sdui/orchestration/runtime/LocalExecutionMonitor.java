package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.FlowInteraction;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenPort;
import com.zwbd.agentnexus.sdui.orchestration.plan.SceneDraft;
import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 终端本地序列的观测，不触发平台续接。缺少完成上报时保持 running，不推断动作成功。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LocalExecutionMonitor {
    private final InteractionTokenPort tokens;
    private final BusinessDeploymentStore deployments;
    private final BusinessRunStore runs;

    public static boolean isMonitoring(String trigger) {
        return trigger != null && (trigger.endsWith("#local-start") || trigger.endsWith("#local-done"));
    }

    @EventListener
    public void onInteraction(FlowInteraction event) {
        var token = tokens.resolveReport(event.token()).orElse(null);
        if (token == null || !event.deviceId().equals(token.deviceId()) || !isMonitoring(token.triggerId())) return;
        var deployment = deployments.find(token.deploymentId()).filter(item -> item.isActive()
                && item.deviceIds().contains(event.deviceId())).orElse(null);
        if (deployment == null) return;
        boolean start = token.triggerId().endsWith("#local-start");
        String trigger = token.triggerId().substring(0, token.triggerId().lastIndexOf("#local-"));
        String source = "local:" + trigger;
        if (start) {
            var run = runs.begin(deployment.businessId(), deployment.id(),                     event.deviceId(), token.flowKey(), source, UUID.randomUUID().toString());
            log.debug("终端本地动作已触发: deployment={}, device={}, flow={}, trigger={}, run={}",
                    deployment.id(), event.deviceId(), token.flowKey(), trigger, run.id());
            return;
        }
        var run = runs.recentOfDevice(event.deviceId(), 200).stream()
                .filter(item -> deployment.id().equals(item.deploymentId()) && source.equals(item.triggerSource())
                        && token.flowKey().equals(item.flowKey()) && !item.isTerminal())
                .findFirst().orElse(null);
        boolean sawStart = run != null;
        if (run == null) run = runs.begin(deployment.businessId(), deployment.id(),                 event.deviceId(), token.flowKey(), source, UUID.randomUUID().toString());
        List<StepSummary> summaries = new ArrayList<>();
        deployment.planOf(event.deviceId()).ifPresent(plan -> plan.scenes().stream()
                .filter(scene -> token.flowKey().equals(scene.name()))
                .flatMap(scene -> scene.bindings().stream()).filter(binding -> trigger.equals(binding.name()))
                .flatMap(binding -> binding.responses().stream())
                .filter(response -> !SceneDraft.ACTION_INTERACTION_REPORT.equals(response.action()))
                .forEach(response -> summaries.add(new StepSummary(summaries.size(), response.action(),
                        event.deviceId(), "ok", Map.of("execution", "terminal", "completionObserved", true,
                                "startObserved", sawStart), null))));
        runs.complete(run.id(), event.deviceId(), BusinessRunStore.STATUS_PASSED, null, null, null, summaries);
        log.debug("终端本地动作已完成: deployment={}, device={}, flow={}, trigger={}, run={}, actions={}",
                deployment.id(), event.deviceId(), token.flowKey(), trigger, run.id(), summaries.size());
    }
}
