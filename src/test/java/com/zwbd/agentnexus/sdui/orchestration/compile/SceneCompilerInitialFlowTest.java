package com.zwbd.agentnexus.sdui.orchestration.compile;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceSlots;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.plan.ScenePlanCodec;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerEntry;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SceneCompilerInitialFlowTest {

    @Test
    void localSequenceUsesAllFourBusinessSlotsBeforeContinuation() {
        var off = new FlowStep(DeviceRole.LOCAL, "feedback.rgb.off", Map.of(), Map.of(), null, Map.of());
        var flow = Flow.of("lights", FlowEntry.external("lights", Map.of()), List.of(off, off, off, off, off));
        var definition = BusinessDefinition.of("biz", "Lights", "", DeviceSlots.LOCAL_ONLY, List.of(), List.of(flow), false);
        var triggers = TriggerCatalog.ofFrozen("biz", List.of(TriggerEntry.external("lights", "lights", Map.of())), null);
        var schema = new DeviceCapabilities(List.of(new DeviceCapabilities.Action("feedback.rgb.off", List.of(),
                List.of("request", "binding"))), null);
        var result = SceneCompiler.compile(definition, triggers, DeviceRole.LOCAL, schema);
        assertTrue(result.ok(), result.messages().toString());
        assertEquals(1, result.platformSteps().size());
        assertEquals(4, result.platformSteps().get(0).stepIndex());
        assertEquals(4, result.scenes().get(0).bindings().get(0).responses().size());
        assertTrue(result.scenes().get(0).bindings().get(0).reportAfter());
    }

    @Test
    void keepsInitialDeviceActionOnPlatformAndPreservesItInFrozenPlan() {
        String businessId = "initial-flow-test";
        String flowKey = "initial";
        Flow initial = Flow.of(flowKey, FlowEntry.initialization(), List.of(new FlowStep(DeviceRole.LOCAL,
                "system.volume.set", Map.of(), Map.of(), null, Map.of())));
        BusinessDefinition definition = BusinessDefinition.of(businessId, "initial flow", "",
                DeviceSlots.LOCAL_ONLY, List.of(), List.of(initial), false);
        TriggerCatalog triggers = TriggerCatalog.compile(definition).catalog();
        DeviceCapabilities capabilities = new DeviceCapabilities(List.of(), null);

        SceneCompiler.Result result = SceneCompiler.compile(definition, triggers,
                DeviceRole.LOCAL, capabilities);

        assertTrue(result.ok(), result.messages().toString());
        assertEquals(1, result.platformSteps().size());
        assertEquals("system.volume.set", result.platformSteps().get(0).step().action());
        assertEquals(flowKey, result.platformSteps().get(0).flowKey());
        assertEquals(0, result.platformSteps().get(0).stepIndex());

        var frozen = ScenePlanCodec.decode(businessId, ScenePlanCodec.toMap(
                triggers, result.scenes(), result.platformSteps(), definition.uis()));
        assertEquals(flowKey, frozen.triggers().initializationFlowKey());
        assertEquals(1, frozen.platformSteps().size());
        assertEquals("system.volume.set", frozen.platformSteps().get(0).step().action());
    }

    @Test
    void requestOnlyCommandRunsOnPlatformBeforeLaterLocalCommands() {
        String businessId = "request-only-test";
        String flowKey = "triggered";
        Flow triggered = Flow.of(flowKey, FlowEntry.external("run", Map.of()), List.of(
                new FlowStep(DeviceRole.LOCAL, "system.volume.set", Map.of(), Map.of(), null, Map.of()),
                new FlowStep(DeviceRole.LOCAL, "feedback.rgb.off", Map.of(), Map.of(), null, Map.of())));
        BusinessDefinition definition = BusinessDefinition.of(businessId, "request only", "",
                DeviceSlots.LOCAL_ONLY, List.of(), List.of(triggered), false);
        TriggerCatalog triggers = TriggerCatalog.ofFrozen(businessId,
                List.of(TriggerEntry.external(flowKey, "run", Map.of())), null);
        DeviceCapabilities capabilities = new DeviceCapabilities(List.of(
                new DeviceCapabilities.Action("system.volume.set", List.of(), List.of("request")),
                new DeviceCapabilities.Action("feedback.rgb.off", List.of(), List.of("request", "binding"))), null);

        SceneCompiler.Result result = SceneCompiler.compile(definition, triggers, DeviceRole.LOCAL, capabilities);

        assertTrue(result.ok(), result.messages().toString());
        assertEquals(List.of("system.volume.set", "feedback.rgb.off"), result.platformSteps().stream()
                .map(step -> step.step().action()).toList());
        assertEquals(1, result.scenes().size());
        assertTrue(result.scenes().get(0).bindings().get(0).responses().isEmpty());
        assertTrue(result.scenes().get(0).bindings().get(0).reportAfter());
    }

    @Test
    void rejectsImageRecipeWhenDeviceUiSchemaHasNoImageMode() {
        String businessId = "image-capability-test";
        Flow initial = Flow.of("initial", null, List.of(new FlowStep(DeviceRole.LOCAL,
                "image.show", Map.of(), Map.of(), null, Map.of())));
        BusinessDefinition definition = BusinessDefinition.of(businessId, "image", "",
                DeviceSlots.LOCAL_ONLY, List.of(), List.of(initial), false);
        DeviceCapabilities capabilities = new DeviceCapabilities(List.of(
                new DeviceCapabilities.Action("display.image.begin", List.of(), List.of("request")),
                new DeviceCapabilities.Action("display.image.end", List.of(), List.of("request"))),
                new DeviceCapabilities.Surface(null, List.of("section")));

        SceneCompiler.Result result = SceneCompiler.compile(definition,
                TriggerCatalog.ofFrozen(businessId, List.of(), "initial"), DeviceRole.LOCAL, capabilities);

        assertTrue(!result.ok());
        assertEquals("flows[0].steps[0].action", result.problems().get(0).location());
    }
    @Test
    void menuConfirmationSinksLocalPrefixAndReportsAfterForPlatformContinuation() {
        Flow flow = Flow.of("details", FlowEntry.device("menu", "menu.item.1"), List.of(
                new FlowStep(DeviceRole.LOCAL, "feedback.rgb.off", Map.of(), Map.of(), null, Map.of()),
                new FlowStep(DeviceRole.LOCAL, "ui.show", Map.of(), Map.of(), "details-page", Map.of())));
        BusinessDefinition definition = BusinessDefinition.of("menu-business", "Menu", "",
                DeviceSlots.LOCAL_ONLY, List.of(), List.of(flow), false);
        TriggerCatalog triggers = TriggerCatalog.ofFrozen("menu-business",
                List.of(TriggerEntry.device("details", "menu", "menu.item.1")), null);
        DeviceCapabilities capabilities = new DeviceCapabilities(List.of(
                new DeviceCapabilities.Action("feedback.rgb.off", List.of(), List.of("request", "binding")),
                new DeviceCapabilities.Action("display.section.set", List.of(), List.of("request"))), null);

        SceneCompiler.Result result = SceneCompiler.compile(definition, triggers, DeviceRole.LOCAL, capabilities);

        assertTrue(result.ok(), result.messages().toString());
        // 菜单触发同样执行连续本地前缀，之后由绑定收尾上报交给平台续接。
        assertEquals(List.of("ui.show"), result.platformSteps().stream()
                .map(step -> step.step().action()).toList());
        var binding = result.scenes().get(0).bindings().get(0);
        assertEquals(List.of("feedback.rgb.off"), binding.responses().stream()
                .map(response -> response.action()).toList());
        assertTrue(binding.reportAfter());
        var frozen = ScenePlanCodec.decode("menu-business", ScenePlanCodec.toMap(
                triggers, result.scenes(), result.platformSteps(), definition.uis()));
        var frozenBinding = frozen.scenes().get(0).bindings().get(0);
        assertEquals("menu.item.1", frozenBinding.name());
        assertEquals(binding.responses(), frozenBinding.responses());
        assertTrue(frozenBinding.reportAfter());
    }

    @Test
    void savedLightRecipeIsAlwaysPlatformExecutedWithFixedReference() {
        var step = new FlowStep(DeviceRole.LOCAL, "light.sequence", Map.of("creationId", new com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Literal("fixed")), Map.of(), null, Map.of());
        var flow = Flow.of("lights", FlowEntry.external("lights", Map.of()), List.of(step));
        var definition = BusinessDefinition.of("biz", "Lights", "", DeviceSlots.LOCAL_ONLY, List.of(), List.of(flow), false);
        var triggers = TriggerCatalog.ofFrozen("biz", List.of(TriggerEntry.external("lights", "lights", Map.of())), null);
        var schema = new DeviceCapabilities(List.of(new DeviceCapabilities.Action("feedback.rgb.sequence.play", List.of(), List.of("request"))), null);
        var result = SceneCompiler.compile(definition, triggers, DeviceRole.LOCAL, schema);
        assertTrue(result.ok(), result.messages().toString());
        assertEquals(1, result.platformSteps().size());
        assertEquals("light.sequence", result.platformSteps().get(0).step().action());
        assertTrue(result.scenes().stream().flatMap(scene -> scene.bindings().stream()).flatMap(binding -> binding.responses().stream())
                .noneMatch(response -> response.action().equals("light.sequence") || response.action().equals("feedback.rgb.sequence.play")));
    }

}
