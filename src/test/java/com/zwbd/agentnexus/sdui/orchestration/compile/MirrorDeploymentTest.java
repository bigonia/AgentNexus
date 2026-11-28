package com.zwbd.agentnexus.sdui.orchestration.compile;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.orchestration.contract.DeviceCapabilityQuery;
import com.zwbd.agentnexus.sdui.orchestration.model.*;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.LinkedHashMap;
import com.zwbd.agentnexus.sdui.orchestration.contract.*;
import com.zwbd.agentnexus.sdui.orchestration.deploy.*;
import com.zwbd.agentnexus.sdui.orchestration.runtime.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.assertThat;

class MirrorDeploymentTest {
    private final DeviceCapabilities schema = new DeviceCapabilities(List.of(
            new DeviceCapabilities.Action("audio.capture.start", List.of(), List.of("request")),
            new DeviceCapabilities.Action("audio.capture.stop", List.of(), List.of("request")),
            new DeviceCapabilities.Action("audio.playback.start", List.of(), List.of("request")),
            new DeviceCapabilities.Action("audio.playback.stop", List.of(), List.of("request")),
            new DeviceCapabilities.Action("display.section.set", List.of(), List.of("request"))),
            new DeviceCapabilities.Surface(new DeviceCapabilities.Ui(List.of("text_section"), Map.of())));

    @Test
    void mirrorInstantiatesLocalRecordingAndRemotePlaybackOnBothEndsWithoutMutatingSource() {
        var home = new UiResource("home", DeviceRole.LOCAL, "text_section", Map.of("text", "按键说话"));
        var record = new FlowStep(DeviceRole.LOCAL, "audio.record", Map.of("mode", ValueArgument.of("toggle")),
                Map.of("result", ValueReference.of("recording")), null, Map.of());
        var play = new FlowStep(DeviceRole.TARGET, "audio.play", Map.of("source", ValueArgument.of("@recording")),
                Map.of(), null, Map.of());
        var talk = Flow.of("talk", FlowEntry.device("home", "button.pwr.short_press"), List.of(record, play));
        var external = Flow.of("say", FlowEntry.external("say", Map.of("text", "text")), List.of(
                new FlowStep(DeviceRole.TARGET, "audio.play", Map.of("source", ValueArgument.of("@say.text")),
                        Map.of(), null, Map.of())));
        var definition = BusinessDefinition.of("walkie", "对讲机", "", DeviceSlots.LOCAL_AND_TARGET,
                List.of(home), List.of(talk, external), true);
        DeviceCapabilityQuery capabilities = id -> Optional.of(schema);
        var outcome = new CompilationService(capabilities).compile(definition,
                TriggerCatalog.compile(definition).catalog(), "A", List.of("B"));
        assertThat(outcome.ok()).as(outcome.messages().toString()).isTrue();
        Map<String, FrozenScenePlan> plans = new LinkedHashMap<>();
        for (String device : List.of("A", "B")) {
            var result = outcome.devices().get(device);
            assertThat(result.platformSteps().stream().filter(step -> step.flowKey().equals("talk"))
                    .map(step -> step.target()).toList()).containsExactly(DeviceRole.LOCAL, DeviceRole.TARGET);
            var effective = outcome.definitions().get(device);
            var plan = new FrozenScenePlan(TriggerCatalog.compile(effective).catalog(), result.scenes(),
                    result.platformSteps(), effective.uis());
            assertThat(plan.initialUiOf(DeviceRole.LOCAL)).isEmpty();
            plans.put(device, plan);
        }
        assertThat(outcome.definitions().get("B").externalEntryNames()).isEmpty();
        assertThat(outcome.definitions().get("A").externalEntryNames()).containsKey("say");
        assertThat(definition.uis().get(0).owner()).isEqualTo(DeviceRole.LOCAL);
        assertThat(definition.flows().get(0).steps().get(0).target()).isEqualTo(DeviceRole.LOCAL);
        var executor = mock(PlatformStepExecutor.class);
        when(executor.execute(anyString(), any(), any(), any(), any(), any())).thenAnswer(call -> {
            var step = (com.zwbd.agentnexus.sdui.orchestration.plan.PlanStep) call.getArgument(1);
            return new PlatformStepExecutor.StepExecution(true, step.step().action(), Map.of(), null);
        });
        var service = new FlowRuntimeService(mock(FlowRuntimePorts.RecordedAudio.class), mock(InteractionTokenPort.class),
                mock(BusinessDeploymentStore.class), mock(BusinessRunStore.class), executor, mock(ScreenOwnership.class),
                mock(ExternalInvocationRegistry.class), mock(com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher.class),
                mock(FlowRuntimePorts.DeviceWork.class));
        var deployment = new DeploymentSnapshot("mirror-test", "walkie", "active", new DeviceBindings("A", List.of("B")),
                Map.of("mirror", true), plans, Map.of(), java.time.LocalDateTime.now(), null);
        for (String device : List.of("A", "B")) {
            assertThat(service.continueFlow(new FlowRuntimeService.FlowContext(device, deployment, "talk", null,
                    Map.of(), device + "-call", device + "-run")).status()).isEqualTo("passed");
        }
        var order = inOrder(executor);
        order.verify(executor).execute(eq("A"), argThat(step -> step.step().action().equals("audio.record")), any(), any(), any(), any());
        order.verify(executor).execute(eq("B"), argThat(step -> step.step().action().equals("audio.play")), any(), any(), any(), any());
        order.verify(executor).execute(eq("B"), argThat(step -> step.step().action().equals("audio.record")), any(), any(), any(), any());
        order.verify(executor).execute(eq("A"), argThat(step -> step.step().action().equals("audio.play")), any(), any(), any(), any());
        var oneWay = new CompilationService(capabilities).compile(definition.withMirror(false),
                TriggerCatalog.compile(definition).catalog(), "A", List.of("B"));
        assertThat(oneWay.devices().get("B").scenes()).isEmpty();
    }
}
