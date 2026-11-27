package com.zwbd.agentnexus.sdui.orchestration.plan;

import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerEntry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScenePlanCodecTest {

    @Test
    void persistsVersionedProtocolNeutralSceneDraft() {
        SceneDraft scene = new SceneDraft("sc-a", "say", List.of(
                new SceneDraft.Binding(
                        SceneDraft.TriggerKind.EXTERNAL,
                        "say",
                        List.of(new SceneDraft.Response(
                                SceneDraft.ACTION_INTERACTION_REPORT, Map.of("value", "ok"))))));

        PlanStep platformStep = PlanStep.platform(FlowStep.platformStep("ai.stt"), "say", 1, "platform action");
        PlanStep initialStep = PlanStep.platform(FlowStep.platformStep("platform.callback"), "start", 0,
                "initial activation");
        TriggerCatalog catalog = TriggerCatalog.ofFrozen("biz", List.of(
                TriggerEntry.initialization("start"),
                TriggerEntry.external("say", "say", Map.of("value", ValueType.TEXT))), "start");
        Map<String, Object> plan = ScenePlanCodec.toMap(catalog, List.of(scene),
                List.of(initialStep, platformStep), List.of());
        Map<?, ?> sceneNode = (Map<?, ?>) ((List<?>) plan.get("scenes")).get(0);
        Map<?, ?> binding = (Map<?, ?>) ((List<?>) sceneNode.get("bindings")).get(0);
        Map<?, ?> response = (Map<?, ?>) ((List<?>) binding.get("responses")).get(0);

        assertEquals(ScenePlanCodec.PLAN_VERSION, plan.get("planVersion"));
        assertEquals("external", binding.get("triggerKind"));
        assertEquals("say", binding.get("trigger"));
        assertEquals(SceneDraft.ACTION_INTERACTION_REPORT, response.get("action"));
        assertFalse(binding.containsKey("source"));
        assertFalse(binding.containsKey("wireTrigger"));
        assertTrue(ScenePlanCodec.supports(plan));
        FrozenScenePlan frozen = ScenePlanCodec.decode("biz", plan);
        assertEquals(List.of(scene), frozen.scenes());
        assertEquals(catalog.entries(), frozen.triggers().entries());
        assertEquals("start", frozen.triggers().initializationFlowKey());
        assertEquals(List.of(initialStep, PlanStep.platform(
                FlowStep.platformStep("ai.stt"), "say", 1, "platform action")), frozen.platformSteps());
        assertEquals("sc-a", frozen.initialSceneId());

        List<PlanStep> restored = frozen.platformSteps();
        assertEquals(2, restored.size());
        assertEquals("start", restored.get(0).flowKey());
        assertEquals("say", restored.get(1).flowKey());
        assertEquals("ai.stt", restored.get(1).step().action());
    }

    @Test
    void rejectsMissingAndUnknownPlanVersions() {
        assertFalse(ScenePlanCodec.supports(Map.of()));
        assertFalse(ScenePlanCodec.supports(Map.of("planVersion", 1)));
        assertFalse(ScenePlanCodec.supports(Map.of("planVersion", "2")));
        assertFalse(ScenePlanCodec.supports(Map.of("planVersion", 2.0)));
        assertFalse(ScenePlanCodec.supports(Map.of("planVersion", 2.5)));
        assertTrue(ScenePlanCodec.supports(Map.of("planVersion", 2)));
        assertTrue(ScenePlanCodec.supports(Map.of("planVersion", 3)));
    }

    @Test
    void rejectsMalformedSceneInsteadOfSilentlyDroppingIt() {
        Map<String, Object> malformed = Map.of("planVersion", 3, "scenes", List.of(
                Map.of("id", "sc-a", "name", "say", "bindings", List.of(
                        Map.of("trigger", "say", "responses", List.of())))));

        assertThrows(IllegalArgumentException.class, () -> ScenePlanCodec.decode("biz", malformed));
    }

    @Test
    void validatesRuntimeStepsAndUiSectionAsPartOfTheWholePlan() {
        Map<String, Object> malformed = Map.of(
                "planVersion", 3,
                "entries", List.of(),
                "initializationFlowKey", "",
                "scenes", List.of(),
                "platformSteps", List.of(Map.of("kind", "platform")),
                "uis", List.of());

        assertThrows(IllegalArgumentException.class, () -> ScenePlanCodec.decode("biz", malformed));
        assertThrows(IllegalArgumentException.class, () -> ScenePlanCodec.decode("biz", Map.of(
                "planVersion", 3, "entries", List.of(), "initializationFlowKey", "",
                "scenes", List.of(), "platformSteps", List.of(), "uis", "not-an-array")));
    }

    @Test
    void rejectsTriggerCatalogThatDoesNotMatchSceneBindings() {
        SceneDraft scene = new SceneDraft("sc-a", "say", List.of(
                new SceneDraft.Binding(SceneDraft.TriggerKind.EXTERNAL, "different-name", List.of())));
        TriggerCatalog catalog = TriggerCatalog.ofFrozen("biz", List.of(
                TriggerEntry.external("say", "say", Map.of())), "start");
        Map<String, Object> plan = ScenePlanCodec.toMap(catalog, List.of(scene), List.of(
                PlanStep.platform(FlowStep.platformStep("platform.callback"), "start", 0, "initial")), List.of());

        assertThrows(IllegalArgumentException.class, () -> ScenePlanCodec.decode("biz", plan));
    }

    @Test
    void roundTripsRuntimeStepReferencesNullLiteralsAndTargetUi() {
        Map<String, ValueArgument> inputs = new LinkedHashMap<>();
        inputs.put("text", ValueArgument.of("@say.text"));
        inputs.put("optional", ValueArgument.of(null));
        FlowStep source = new FlowStep(DeviceRole.TARGET, "ui.show", inputs,
                Map.of("result", ValueReference.of("say.result")), "peer_status",
                Map.of("title", ValueArgument.of("@say.text"), "text", ValueArgument.of("新的正文\n第二行")));
        PlanStep step = PlanStep.platform(source, "peer.done", 2, "display on peer");
        UiResource ui = new UiResource("peer_status", DeviceRole.TARGET, "text_section", Map.of("label", "Peer"));
        Map<String, Object> plan = ScenePlanCodec.toMap(
                TriggerCatalog.ofFrozen("biz", List.of(), null), List.of(), List.of(step), List.of(ui));

        FrozenScenePlan frozen = ScenePlanCodec.decode("biz", plan);
        assertEquals(step, frozen.platformSteps().get(0));
        // 没有初始化入口时，已冻结的界面仍保留，但不会成为初始化界面。
        assertTrue(frozen.initialUiOf(DeviceRole.TARGET).isEmpty());
        assertTrue(frozen.initialUiOf(DeviceRole.LOCAL).isEmpty());
        assertEquals(Map.of(ui.key(), ui), frozen.uisByKey());
    }
    @Test
    void derivesInitializationFromFrozenEntriesWhenSummaryFieldIsAbsent() {
        Map<String, Object> plan = ScenePlanCodec.toMap(
                TriggerCatalog.ofFrozen("biz", List.of(TriggerEntry.initialization("start")), "start"),
                List.of(), List.of(), List.of());
        plan.remove("initializationFlowKey");

        assertEquals("start", ScenePlanCodec.decode("biz", plan).triggers().initializationFlowKey());
    }

    @Test
    void readsPlanWithoutInitializationWhenSummaryFieldIsAbsent() {
        Map<String, Object> plan = ScenePlanCodec.toMap(
                TriggerCatalog.ofFrozen("biz", List.of(), null), List.of(), List.of(), List.of());
        plan.remove("initializationFlowKey");

        assertTrue(ScenePlanCodec.decode("biz", plan).triggers().initializationFlowKey() == null);
    }

    @Test
    void rejectsConflictingSummaryAndDuplicateInitializationEntries() {
        Map<String, Object> plan = ScenePlanCodec.toMap(
                TriggerCatalog.ofFrozen("biz", List.of(TriggerEntry.initialization("start")), "start"),
                List.of(), List.of(), List.of());
        plan.put("initializationFlowKey", "other");
        assertThrows(IllegalArgumentException.class, () -> ScenePlanCodec.decode("biz", plan));

        plan.remove("initializationFlowKey");
        plan.put("entries", List.of(
                Map.of("kind", "initialization", "flowKey", "start", "values", Map.of()),
                Map.of("kind", "initialization", "flowKey", "other", "values", Map.of())));
        assertThrows(IllegalArgumentException.class, () -> ScenePlanCodec.decode("biz", plan));
    }

}
