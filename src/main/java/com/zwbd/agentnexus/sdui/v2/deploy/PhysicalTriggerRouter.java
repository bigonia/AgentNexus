package com.zwbd.agentnexus.sdui.v2.deploy;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.business.BusinessInteraction;
import com.zwbd.agentnexus.sdui.v2.business.InteractionTokenService;
import com.zwbd.agentnexus.sdui.v2.business.TriggerBinding;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Physical entry reports run on the device lane; firmware never chooses a business. */
@Component
@RequiredArgsConstructor
@Slf4j
public class PhysicalTriggerRouter {
    private final BusinessConfigService configs;
    private final InteractionTokenService tokens;
    private final BusinessDeploymentStore deployments;
    private final BusinessRunStore runs;
    private final PrimaryViewPublisher views;
    private final com.zwbd.agentnexus.sdui.orchestration.runtime.FlowRuntimeService runtime;
    private final com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.DeviceWork deviceWork;

    @EventListener
    public void route(BusinessInteraction entry) {
        if (!entry.triggerId().endsWith("#route")) return;
        var deployment = deployments.find(entry.deploymentId()).filter(value -> value.isActive()).orElse(null);
        var state = configs.deploymentState(entry.deviceId(), entry.deploymentId()).orElse(null);
        if (deployment == null || state == null || !state.confirmedByDevice()) return;
        String trigger = entry.triggerId().substring(0, entry.triggerId().length() - "#route".length());
        TriggerBinding execution = state.config().triggers().stream()
                .filter(TriggerBinding::isPlatformTrigger).filter(binding -> trigger.equals(binding.triggerId()))
                .filter(binding -> binding.responses().stream().anyMatch(response -> {
                    Object token = response.params().get("token");
                    return token instanceof String text && tokens.resolveReport(text)
                            .map(ref -> Objects.equals(entry.flowKey(), ref.flowKey())).orElse(false);
                })).findFirst().orElse(null);
        if (execution == null) return;
        try {
            deviceWork.advanceGeneration(entry.deviceId());
            var plan = deployment.planOf(entry.deviceId()).orElseThrow();
            String uiKey = plan.triggers().entries().stream()
                    .filter(value -> entry.flowKey().equals(value.flowKey())).map(value -> value.ui())
                    .filter(Objects::nonNull).findFirst().orElse(null);
            var ui = uiKey == null ? null : plan.uisByKey().get(uiKey);
            String scene = state.config().sceneIdOfToken(execution.token());
            boolean activated = ui == null ? views.reactivateScene(entry.deviceId(), scene).join().ok()
                    : views.publishSection(entry.deviceId(), Map.of("sectionId", ui.key(),
                            "sectionType", ui.template(), "fields", ui.fields() == null ? Map.of() : ui.fields()), scene);
            if (!activated) throw new IllegalStateException("entry_view_failed");
            var outcome = configs.trigger(entry.deviceId(), execution.token()).join();
            if (!outcome.ok()) throw new IllegalStateException(outcome.error());
        } catch (RuntimeException failure) {
            String error = failure.getMessage() == null ? "physical_trigger_failed" : failure.getMessage();
            var run = runs.begin(deployment.businessId(), deployment.id(), entry.deviceId(), entry.flowKey(),
                    trigger, java.util.UUID.randomUUID().toString());
            runs.complete(run.id(), entry.deviceId(), BusinessRunStore.STATUS_FAILED, 0,
                    "business.trigger", error, List.of());
            runtime.finishFailedEntry(entry.deviceId(), deployment, entry.flowKey());
            log.warn("物理触发执行失败，不继续穿透: device={}, deployment={}, error={}",
                    entry.deviceId(), entry.deploymentId(), error);
        }
    }
}
