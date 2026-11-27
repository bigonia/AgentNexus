package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionEditConflictException;
import com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BusinessEditorAssistantServiceTest {
    private final BusinessAuthoringService authoring = mock(BusinessAuthoringService.class);
    private final ResourceCatalogService materials = mock(ResourceCatalogService.class);
    private final BusinessDraftGenerator generator = mock(BusinessDraftGenerator.class);
    private final BusinessEditorAssistantService service = new BusinessEditorAssistantService(authoring, materials, generator);

    private BusinessAuthoringService.Review review(Map<String, Object> definition, boolean matches, boolean ok) {
        return new BusinessAuthoringService.Review("biz", 3, matches, definition, List.of(),
                new BusinessDiagnosticsService.ValidationDiagnostics("biz", 0, ok, ok ? 0 : 1, 0, List.of(), null), false);
    }

    @Test
    void generationUsesUnsavedDraftAndDiffsAgainstItWithoutSaving() {
        var unsaved = Map.<String, Object>of("name", "unsaved");
        var candidate = Map.<String, Object>of("name", "candidate");
        when(authoring.execute(eq("review_business"), anyMap())).thenReturn(review(unsaved, true, true), review(candidate, true, true));
        when(authoring.editorContract()).thenReturn(Map.of());
        when(generator.generate(eq("model"), anyMap())).thenReturn(candidate);
        var result = service.propose("biz", 3, "draft-token", "model", "rename", unsaved);
        assertThat(result.draftToken()).isEqualTo("draft-token");
        assertThat(result.changes()).singleElement().satisfies(change -> {
            assertThat(change.before()).isEqualTo("unsaved");
            assertThat(change.after()).isEqualTo("candidate");
        });
        verify(generator).generate(eq("model"), argThat(context -> context.get("currentDraft").equals(unsaved)));
        verify(authoring, never()).execute(eq("save_business"), anyMap());
    }

    @Test
    void initialRevisionConflictAvoidsModelCall() {
        when(authoring.execute(eq("review_business"), anyMap())).thenReturn(review(Map.of(), false, true));
        assertThatThrownBy(() -> service.propose("biz", 2, "token", "model", "fix", Map.of()))
                .isInstanceOf(BusinessDefinitionEditConflictException.class);
        verifyNoInteractions(generator);
    }

    @Test
    void concurrentChangeOrInvalidCandidateRemainsVisibleToTheEditor() {
        when(authoring.execute(eq("review_business"), anyMap())).thenReturn(review(Map.of(), true, true), review(Map.of(), false, false));
        when(authoring.editorContract()).thenReturn(Map.of());
        when(generator.generate(anyString(), anyMap())).thenReturn(Map.of());
        var result = service.propose("biz", 3, "token", "model", "fix", Map.of());
        assertThat(result.review().revisionMatches()).isFalse();
        assertThat(result.review().validation().ok()).isFalse();
        verify(authoring, never()).execute(eq("save_business"), anyMap());
    }
}
