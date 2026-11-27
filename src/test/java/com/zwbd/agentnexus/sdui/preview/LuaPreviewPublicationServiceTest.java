package com.zwbd.agentnexus.sdui.preview;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class LuaPreviewPublicationServiceTest {
    private final ObjectMapper json = new ObjectMapper();
    private final LuaPreviewStore store = mock(LuaPreviewStore.class);
    private final LuaAuthoringContextService contexts = mock(LuaAuthoringContextService.class);
    private final ResourceCatalogService resources = mock(ResourceCatalogService.class);
    private final LuaPreviewPublicationService service = new LuaPreviewPublicationService(store, contexts, resources, json);

    private ObjectNode candidate(String hash, boolean valid, String... types) {
        var record = json.createObjectNode().put("sourceSha256", hash).put("contextId", "context")
                .put("profileSha256", "profile").put("deviceId", "device").put("publishable", valid);
        record.putObject("baseline").put("moduleSha256", "before");
        var sections = record.putObject("manifest").putArray("sections");
        for (String type : types) sections.addObject().put("type", type);
        record.putArray("cases").addObject().put("sectionType", "custom.one");
        return record;
    }

    @Test void cannotCombineImagesFromDifferentSourceVersions() {
        when(store.get("one", "preview")).thenReturn(candidate("first", true, "custom.one"));
        when(store.get("two", "preview")).thenReturn(candidate("second", true, "custom.one"));
        assertThatThrownBy(() -> service.save("Title", List.of("one", "two"), true, List.of()))
                .isInstanceOf(LuaPreviewException.class).hasMessageContaining("preview_mismatch");
        verifyNoInteractions(resources);
    }

    @Test void successfulCaseCannotHideAnotherFailedCase() {
        when(store.get("one", "preview")).thenReturn(candidate("source", false, "custom.one"));
        assertThatThrownBy(() -> service.save("Title", List.of("one"), true, List.of()))
                .isInstanceOf(LuaPreviewException.class).hasMessageContaining("preview_blocked");
        verifyNoInteractions(resources);
    }

    @Test void fullModuleNeedsEveryDeclaredPageCovered() {
        when(store.get("one", "preview")).thenReturn(candidate("source", true, "custom.one", "custom.two"));
        assertThatThrownBy(() -> service.save("Title", List.of("one"), true, List.of()))
                .isInstanceOf(LuaPreviewException.class).hasMessageContaining("preview_coverage_missing");
        verifyNoInteractions(resources);
    }

    @Test void liveBootChangeBlocksReleaseButExplicitHistoricalRecoveryRemainsPossible() {
        when(contexts.profileHash()).thenReturn("profile");
        when(contexts.workerImage()).thenReturn("");
        var evidence = candidate("source", true, "custom.one");
        var changed = json.createObjectNode().put("state", "loaded").put("boot_sha256", "someone-else");
        assertThatThrownBy(() -> service.assertObserved(evidence, changed, "target"))
                .isInstanceOf(LuaPreviewException.class).hasMessageContaining("module_baseline_changed");
        assertThatCode(() -> service.assertObserved(json.createObjectNode().put("kind", "historical_recovery"), changed, "previous"))
                .doesNotThrowAnyException();
    }
}
