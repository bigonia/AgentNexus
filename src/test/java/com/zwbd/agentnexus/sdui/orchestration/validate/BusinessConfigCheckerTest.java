package com.zwbd.agentnexus.sdui.orchestration.validate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceSlots;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class BusinessConfigCheckerTest {

    @Test
    void projectsValidationFactsAsTypedRecordsWithStableJsonShape() {
        Flow flow = Flow.of("say", FlowEntry.external("say", Map.of("text", "text")), List.of());
        BusinessDefinition definition = BusinessDefinition.of("biz-1", "Say", "", DeviceSlots.LOCAL_ONLY,
                List.of(), List.of(flow), false);
        BusinessConfigChecker checker = new BusinessConfigChecker(null, null, org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService.class));

        BusinessConfigChecker.Result result = checker.check(definition,
                BusinessConfigChecker.Context.withOccupancy(2, 1));

        assertThat(result.facts()).isInstanceOf(BusinessConfigChecker.Facts.class);
        var value = result.facts().values().get("say").get(0);
        assertThat(value.name()).isEqualTo("@say.text");
        assertThat(value.type()).isEqualTo("text");
        assertThat(value.fromTrigger()).isTrue();
        assertThat(value.stepIndex()).isNull();

        JsonNode json = new ObjectMapper().valueToTree(result.projection());
        JsonNode facts = json.get("facts");
        assertThat(facts.get("scenes").get("local").get("occupiedByOthers").asInt()).isEqualTo(2);
        assertThat(facts.get("scenes").get("target").get("occupiedByOthers").asInt()).isEqualTo(1);
        assertThat(facts.get("values").get("say").get(0).get("name").asText()).isEqualTo("@say.text");
        assertThat(facts.get("values").get("say").get(0).get("stepIndex").isNull()).isTrue();
        JsonNode problem = new ObjectMapper().valueToTree(ConfigProblem.error(
                "example_error", "flows[0]", null, null, "fix it"));
        assertThat(problem.get("severity").asText()).isEqualTo("error");
        assertThat(problem.get("expected").isNull()).isTrue();
    }
    @Test
    void validatesMenuItemAndActionAsOneBinding() {
        var ui = new com.zwbd.agentnexus.sdui.orchestration.model.UiResource("menu",
                com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole.LOCAL, "menu_section",
                Map.of("items", List.of(Map.of("label", "详情", "token", "@details"))));
        Flow flow = Flow.of("details", FlowEntry.device("menu", "menu.item.1"), List.of());
        var valid = BusinessDefinition.of("menu-business", "Menu", "", DeviceSlots.LOCAL_ONLY,
                List.of(ui), List.of(flow), false);
        var checker = new BusinessConfigChecker(new com.zwbd.agentnexus.sdui.v2.V2UiTemplateCatalogAdapter(
                new com.zwbd.agentnexus.sdui.v2.display.V2SectionCatalog(),
                org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.v2.display.DevicePageCatalogService.class),
                org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService.class)), null, org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService.class));
        assertThat(checker.check(valid, BusinessConfigChecker.Context.CONFIG_TIME).problems()).noneMatch(problem -> problem.code().startsWith("menu_"));

        Flow mismatched = Flow.of("details", FlowEntry.device("menu", "menu.item.2"), List.of());
        var invalid = BusinessDefinition.of("menu-business", "Menu", "", DeviceSlots.LOCAL_ONLY,
                List.of(ui), List.of(mismatched), false);
        assertThat(checker.check(invalid, BusinessConfigChecker.Context.CONFIG_TIME).problems()).anyMatch(problem -> "menu_binding_invalid".equals(problem.code()));
        assertThat(checker.check(invalid, BusinessConfigChecker.Context.CONFIG_TIME).problems()).anyMatch(problem -> "menu_action_missing".equals(problem.code()));
    }

    @Test
    void rejectsForwardAndCrossFlowReferencesWhileAcceptingUnifiedProducts() {
        var catalog = new com.zwbd.agentnexus.sdui.orchestration.catalog.ActionCatalogService(new PlatformActionContracts());
        var checker = new BusinessConfigChecker(null, catalog, org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService.class));
        var capture = new com.zwbd.agentnexus.sdui.orchestration.model.FlowStep(
                com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole.LOCAL, "audio.record",
                Map.of("mode", com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.of("timed")),
                Map.of("result", new com.zwbd.agentnexus.sdui.orchestration.model.ValueReference("capture.result")), null, Map.of());
        var play = new com.zwbd.agentnexus.sdui.orchestration.model.FlowStep(
                com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole.LOCAL, "audio.play",
                Map.of("source", com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.of("@capture.result")),
                Map.of(), null, Map.of());
        var valid = BusinessDefinition.of("audio", "Audio", "", DeviceSlots.LOCAL_ONLY, List.of(),
                List.of(Flow.of("capture", null, List.of(capture, play))), false);
        assertThat(checker.check(valid).problems()).noneMatch(problem -> problem.code().equals("reference_before_produced"));
        var forward = BusinessDefinition.of("audio", "Audio", "", DeviceSlots.LOCAL_ONLY, List.of(),
                List.of(Flow.of("capture", null, List.of(play, capture))), false);
        assertThat(checker.check(forward).problems()).anyMatch(problem -> problem.code().equals("reference_before_produced"));
        var cross = BusinessDefinition.of("audio", "Audio", "", DeviceSlots.LOCAL_ONLY, List.of(),
                List.of(Flow.of("capture", null, List.of(capture)), Flow.of("other", FlowEntry.external("other", Map.of()), List.of(play))), false);
        assertThat(checker.check(cross).problems()).anyMatch(problem -> problem.code().equals("reference_cross_flow"));

    }
}
