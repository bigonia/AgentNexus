package com.zwbd.agentnexus.sdui.orchestration.diagnostics;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.contract.ActionCatalog;
import com.zwbd.agentnexus.sdui.orchestration.catalog.ActionCatalogService;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.orchestration.contract.DeviceCapabilityQuery;
import com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceSlots;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.orchestration.validate.BusinessConfigChecker;
import com.zwbd.agentnexus.sdui.orchestration.validate.PlatformActionContracts;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BusinessDiagnosticsServiceTest {

    @Test
    void compileDiagnosticsExposeSharedConfigProblemWithoutRemapping() {
        BusinessDefinition definition = BusinessDefinition.of("biz-1", "Tap", "", DeviceSlots.LOCAL_ONLY,
                List.of(new UiResource("home", DeviceRole.LOCAL, "menu_section", Map.of())),
                List.of(Flow.of("tap", FlowEntry.device("home", "button.ok"),
                        List.of(FlowStep.deviceStep(DeviceRole.LOCAL, "button.press")))), false);
        DeviceCapabilities schema = new DeviceCapabilities(
                List.of(new DeviceCapabilities.Action("other.command", List.of(), List.of("request"))),
                new DeviceCapabilities.Surface(new DeviceCapabilities.Ui(List.of("menu_section"), Map.of())));
        BusinessDiagnosticsService service = service(definition, schema, new BusinessConfigChecker(null, null, org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService.class)));

        var diagnostics = service.compile("biz-1", "device-1", "local").orElseThrow();

        assertThat(diagnostics.problems()).singleElement()
                .extracting(ConfigProblem::code).isEqualTo(ConfigProblem.Codes.ACTION_NOT_SINKABLE);
        JsonNode problem = new ObjectMapper().valueToTree(diagnostics).get("problems").get(0);
        assertThat(problem.get("severity").asText()).isEqualTo("error");
        assertThat(problem.get("location").asText()).isEqualTo("flows[tap].steps[0]");
    }

    @Test
    void validationDiagnosticsExposeTheSameProblemTypeAndWireSeverity() {
        BusinessDefinition definition = BusinessDefinition.of("biz-1", "Invalid", "", DeviceSlots.of(false, false),
                List.of(), List.of(), false);
        BusinessDiagnosticsService service = service(definition, null, new BusinessConfigChecker(null, null, org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService.class)));

        var diagnostics = service.validate("biz-1", 0, 0).orElseThrow();

        assertThat(diagnostics.problems()).singleElement()
                .extracting(ConfigProblem::code).isEqualTo(ConfigProblem.Codes.LOCAL_SLOT_MISSING);
        JsonNode problem = new ObjectMapper().valueToTree(diagnostics).get("problems").get(0);
        assertThat(problem.get("severity").asText()).isEqualTo("error");
    }

    @Test
    void businessCatalogExposesPlaybackCapabilityInsteadOfTransportCommands() {
        DeviceCapabilities schema = new DeviceCapabilities(List.of(
                new DeviceCapabilities.Action("audio.playback.start", List.of(), List.of("request")),
                new DeviceCapabilities.Action("audio.playback.stop", List.of(), List.of("request")),
                new DeviceCapabilities.Action("system.volume.set", List.of(), List.of("request")),
                new DeviceCapabilities.Action("system.reboot", List.of(), List.of("request"))), null);
        DeviceCapabilityQuery capabilities = mock(DeviceCapabilityQuery.class);
        when(capabilities.capabilitiesOf("device-1")).thenReturn(Optional.of(schema));
        var service = new BusinessDiagnosticsService(mock(BusinessDefinitionStore.class), capabilities,
                mock(UiTemplateCatalog.class), mock(BusinessConfigChecker.class),
                new ActionCatalogService(new PlatformActionContracts()), mock(ProviderRegistry.class));

        var names = service.actions("device-1").actions().stream()
                .map(BusinessDiagnosticsService.ActionProjection::action).toList();

        assertThat(names).contains("audio.play", "system.volume.set", "ai.stt", "ai.tts")
                .doesNotContain("audio.playback.start", "audio.playback.stop", "system.reboot");
    }

    private static BusinessDiagnosticsService service(BusinessDefinition definition,
                                                      DeviceCapabilities schema,
                                                      BusinessConfigChecker checker) {
        BusinessDefinitionStore definitions = mock(BusinessDefinitionStore.class);
        when(definitions.find("biz-1")).thenReturn(Optional.of(new BusinessDefinitionStore.Stored(definition, 1)));
        DeviceCapabilityQuery capabilities = mock(DeviceCapabilityQuery.class);
        when(capabilities.capabilitiesOf("device-1")).thenReturn(Optional.ofNullable(schema));
        return new BusinessDiagnosticsService(definitions, capabilities, mock(UiTemplateCatalog.class), checker,
                mock(ActionCatalog.class), mock(ProviderRegistry.class));
    }
}
