package com.zwbd.agentnexus.sdui.orchestration.trigger;

import com.zwbd.agentnexus.sdui.orchestration.compile.SceneCompiler;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceSlots;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.plan.ScenePlanCodec;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class InitializationTriggerTest {
    private BusinessDefinition definition(List<Flow> flows) {
        return BusinessDefinition.of("init-test", "初始化", "", DeviceSlots.LOCAL_ONLY,
                List.of(), flows, false);
    }

    @Test
    void initializationIsOptionalAndMissingEntryDoesNotBecomeInitialization() {
        assertTrue(TriggerCatalog.compile(definition(List.of())).ok());
        var definition = definition(List.of(Flow.of("draft", null, List.of())));
        var result = TriggerCatalog.compile(definition);
        assertFalse(result.ok());
        assertNull(result.catalog().initializationFlowKey());
        assertTrue(definition.initializationFlow().isEmpty());
    }

    @Test
    void explicitInitializationMayAppearAfterOtherFlowsAndMustBeUnique() {
        var start = Flow.of("start", FlowEntry.initialization(), List.of());
        var result = TriggerCatalog.compile(definition(List.of(
                Flow.of("call", FlowEntry.external("call", Map.of()), List.of()), start)));
        assertTrue(result.ok());
        assertEquals("start", result.catalog().initializationFlowKey());
        assertEquals("initialization", result.catalog().initialization().orElseThrow().source());
        assertFalse(TriggerCatalog.compile(definition(List.of(start,
                Flow.of("duplicate", FlowEntry.initialization(), List.of())))).ok());
    }

    @Test
    void initializationWithoutPageOrStepsSurvivesDefinitionAndFrozenPlanRoundTrips() {
        var definition = definition(List.of(Flow.of("start", FlowEntry.initialization(), List.of())));
        var restored = BusinessDefinitionCodec.fromMap(BusinessDefinitionCodec.toMap(definition));
        assertEquals(definition, restored);
        var catalog = TriggerCatalog.compile(restored).catalog();
        var compiled = SceneCompiler.compile(restored, catalog, DeviceRole.LOCAL, null);
        assertTrue(compiled.ok());
        assertTrue(compiled.scenes().isEmpty());
        var frozen = ScenePlanCodec.decode(definition.id(), ScenePlanCodec.toMap(
                catalog, compiled.scenes(), compiled.platformSteps(), List.of()));
        assertEquals("start", frozen.triggers().initializationFlowKey());
        assertTrue(frozen.initialUiOf(DeviceRole.LOCAL).isEmpty());
    }

    @Test
    void resourceOrderDoesNotCreateAnInitialPage() {
        var page = new UiResource("unused", DeviceRole.LOCAL, "text_section", Map.of());
        var definition = definition(List.of()).withUis(List.of(page));
        assertTrue(definition.initialUi().isEmpty());
        var frozen = ScenePlanCodec.decode(definition.id(), ScenePlanCodec.toMap(
                TriggerCatalog.compile(definition).catalog(), List.of(), List.of(), List.of(page)));
        assertTrue(frozen.initialUiOf(DeviceRole.LOCAL).isEmpty());
    }

    @Test
    void initializationDeviceStepsRemainOnPlatform() {
        var definition = definition(List.of(Flow.of("start", FlowEntry.initialization(),
                List.of(new FlowStep(DeviceRole.LOCAL, "system.volume.set", Map.of(), Map.of(), null, Map.of())))));
        var catalog = TriggerCatalog.compile(definition).catalog();
        var compiled = SceneCompiler.compile(definition, catalog, DeviceRole.LOCAL, null);
        assertTrue(compiled.scenes().isEmpty());
        assertEquals(1, compiled.platformSteps().size());
        var frozen = ScenePlanCodec.decode(definition.id(), ScenePlanCodec.toMap(
                catalog, compiled.scenes(), compiled.platformSteps(), List.of()));
        assertEquals("system.volume.set", frozen.platformSteps().get(0).step().action());
    }
}
