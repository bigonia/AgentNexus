package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.capability.contract.TriggerSourceCatalog;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionApplicationService;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionEditConflictException;
import com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BusinessAuthoringServiceTest {
    private final BusinessDefinitionApplicationService definitions = mock(BusinessDefinitionApplicationService.class);
    private final BusinessDiagnosticsService diagnostics = mock(BusinessDiagnosticsService.class);
    private final ResourceCatalogService materials = mock(ResourceCatalogService.class);
    private final AgentDeviceService devices = mock(AgentDeviceService.class);
    private final BusinessAuthoringService service = new BusinessAuthoringService(definitions, diagnostics, materials,
            mock(UiTemplateCatalog.class), mock(TriggerSourceCatalog.class), devices, mock(com.zwbd.agentnexus.sdui.workflow.WorkflowV2AgentService.class));

    private Map<String, Object> candidate(boolean dual) {
        return Map.of("name", "欢迎", "devices", dual ? Map.of("local", Map.of(), "target", Map.of()) : Map.of("local", Map.of()),
                "uis", List.of(), "flows", List.of());
    }

    private Map<String, Object> args(int revision, Map<String, Object> definition) {
        return Map.of("businessId", "biz_demo", "expectedRevision", revision, "definition", definition);
    }

    private void valid(boolean ok) {
        when(diagnostics.validateDraft(eq("biz_demo"), anyMap(), eq(0), eq(0))).thenReturn(
                new BusinessDiagnosticsService.ValidationDiagnostics("biz_demo", 0, ok, ok ? 0 : 1, 0, List.of(), null));
    }

    @Test
    void reviewingNormalizesMirrorAndNeverSaves() {
        valid(true);
        var review = (BusinessAuthoringService.Review) service.execute("review_business", args(0, candidate(true)));
        assertThat(review.revisionMatches()).isTrue();
        assertThat(review.definition()).containsEntry("mirror", true);
        assertThat(review.changes()).anyMatch(change -> change.path().equals("/flows"));
        assertThat(review.deviceCompatibilityChecked()).isFalse();
        verify(definitions, never()).save(anyString(), anyInt(), anyMap(), anyString());
    }

    @Test
    void invalidCandidateCannotBeSaved() {
        valid(false);
        assertThatThrownBy(() -> service.execute("save_business", args(0, candidate(false))))
                .isInstanceOf(BusinessAuthoringService.InvalidCandidate.class);
        verify(definitions, never()).save(anyString(), anyInt(), anyMap(), anyString());
    }

    @Test
    void revisionConflictCannotOverwriteAnotherEditor() {
        valid(true);
        when(definitions.find("biz_demo")).thenReturn(Optional.of(new BusinessDefinitionApplicationService.Detail(
                "biz_demo", "欢迎", "", 3, 0, List.of(), false, candidate(false))));
        assertThatThrownBy(() -> service.execute("save_business", args(2, candidate(false))))
                .isInstanceOf(BusinessDefinitionEditConflictException.class);
        verify(definitions, never()).save(anyString(), anyInt(), anyMap(), anyString());
    }

    @Test
    void successfulSaveUsesTheExpectedRevisionAndAgentSource() {
        valid(true);
        when(definitions.save(anyString(), anyInt(), anyMap(), anyString())).thenReturn(
                new BusinessDefinitionApplicationService.Detail("biz_demo", "欢迎", "", 1, 0, List.of(), false, candidate(false)));
        service.execute("save_business", args(0, candidate(false)));
        verify(definitions).save(eq("biz_demo"), eq(0), argThat(value -> Boolean.FALSE.equals(value.get("mirror"))), eq("agent"));
    }

    @Test
    void rejectsFrozenContentAndUnknownModelFieldsBeforePersistence() {
        var definition = new java.util.LinkedHashMap<>(candidate(false));
        definition.put("flows", List.of(Map.of("key", "play", "steps", List.of(Map.of("action", "audio.play",
                "with", Map.of("source", Map.of("source", "catalog", "resourceId", "r1", "frozen", Map.of("sha256", "fake"))))))));
        assertThatThrownBy(() -> service.execute("review_business", args(0, definition))).hasMessageContaining("frozen");
        definition.put("edges", List.of());
        assertThatThrownBy(() -> service.execute("review_business", args(0, definition))).hasMessageContaining("edges");
        verifyNoInteractions(definitions);
    }

    @Test
    void rejectsEntryFieldsThatWouldOtherwiseBeSilentlyDiscarded() {
        var definition = new java.util.LinkedHashMap<>(candidate(false));
        definition.put("flows", List.of(Map.of("key", "init", "entry", Map.of("kind", "initialization", "name", "wrong"), "steps", List.of())));
        assertThatThrownBy(() -> service.execute("review_business", args(0, definition))).hasMessageContaining("entry.name");
        verifyNoInteractions(definitions);
    }

    @Test
    void refusesAnotherAccountsDeviceBeforeReadingItsContracts() {
        assertThatThrownBy(() -> service.execute("get_authoring_contract", Map.of("deviceId", "other")))
                .isInstanceOf(BusinessAuthoringService.Missing.class);
        verifyNoInteractions(diagnostics);
    }

    @Test
    void rejectsFractionalRevisionAndPassesUnsupportedMaterialTypeToSharedFiltering() {
        assertThatThrownBy(() -> service.execute("save_business", Map.of("businessId", "biz_demo", "expectedRevision", 1.5,
                "definition", candidate(false)))).isInstanceOf(IllegalArgumentException.class);
        service.execute("list_materials", Map.of("valueType", "text"));
        verify(materials).list("text");
    }
    @Test
    void editorEmptyOptionalMapsCanBeReviewedWithoutSilentlyDiscardingNonemptyParameters() {
        valid(true);
        var definition = new java.util.LinkedHashMap<>(candidate(false));
        definition.put("flows", List.of(Map.of("key", "external", "entry", Map.of("kind", "external", "name", "go", "values", Map.of(), "valueDescriptions", Map.of()),
                "steps", List.of(Map.of("action", "audio.play", "with", Map.of("tone", "short"), "bind", Map.of(), "produces", Map.of())))));
        assertThatCode(() -> service.execute("review_business", args(0, definition))).doesNotThrowAnyException();
    }

}
