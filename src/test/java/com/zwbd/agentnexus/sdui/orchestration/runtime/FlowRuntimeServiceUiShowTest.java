package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.contract.*;
import com.zwbd.agentnexus.sdui.orchestration.deploy.*;
import com.zwbd.agentnexus.sdui.orchestration.model.*;
import com.zwbd.agentnexus.sdui.orchestration.plan.*;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerEntry;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class FlowRuntimeServiceUiShowTest {
    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void buttonFlowCanRefreshItsEntryPageWithoutTriggeringAnotherFlow(int displayCount) {
        var executor = mock(PlatformStepExecutor.class);
        var runs = mock(BusinessRunStore.class);
        var ui = new UiResource("home", DeviceRole.LOCAL, "text", Map.of());
        var steps = IntStream.range(0, displayCount).mapToObj(index -> PlanStep.platform(
                new FlowStep(DeviceRole.LOCAL, "ui.show", Map.of(), Map.of(), "home", Map.of()),
                "off", index, "display")).toList();
        var plan = new FrozenScenePlan(TriggerCatalog.ofFrozen("biz", List.of(
                TriggerEntry.device("off", "home", "button.plus.short_press"),
                TriggerEntry.device("on", "home", "button.pwr.short_press")), null),
                List.of(), steps, List.of(ui));
        var deployment = new DeploymentSnapshot("deployment", "biz", "active",
                new DeviceBindings("device", List.of()), Map.of(), Map.of("device", plan),
                Map.of(), LocalDateTime.now(), null);
        var service = new FlowRuntimeService(mock(FlowRuntimePorts.RecordedAudio.class),
                mock(InteractionTokenPort.class), mock(BusinessDeploymentStore.class), runs, executor,
                mock(ScreenOwnership.class), mock(ExternalInvocationRegistry.class),
                mock(PrimaryViewPublisher.class), mock(FlowRuntimePorts.DeviceWork.class));
        when(runs.begin(anyString(), anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenAnswer(call -> new BusinessRunStore.Run("run-" + call.getArgument(5), "biz", "deployment",
                        "device", "off", "button.plus.short_press", call.getArgument(5), "running",
                        null, null, null, List.of(), LocalDateTime.now(), null));
        when(executor.execute(eq("device"), any(), any(), eq(ui), eq(plan.sceneIdForUi("home")), any()))
                .thenReturn(PlatformStepExecutor.StepExecution.ok("ui.show", Map.of()));
        var token = new InteractionTokenPort.TokenContext("device", "button.plus.short_press", "deployment", "off");
        var context = new FlowRuntimeService.FlowContext("device", deployment, "off", token, Map.of(), null, null);

        // Each physical press is independent; displaying its page never invokes either button flow.
        for (int press = 0; press < 2; press++) {
            var outcome = service.continueFlow(context);
            assertThat(outcome.status()).isEqualTo(BusinessRunStore.STATUS_PASSED);
            assertThat(outcome.stepSummaries()).hasSize(displayCount);
        }
        verify(executor, times(2 * displayCount)).execute(eq("device"), any(), any(), eq(ui),
                eq(plan.sceneIdForUi("home")), any());
        verify(runs, times(2)).begin(eq("biz"), eq("deployment"), eq("device"), eq("off"),
                eq("button.plus.short_press"), anyString());
    }
}
