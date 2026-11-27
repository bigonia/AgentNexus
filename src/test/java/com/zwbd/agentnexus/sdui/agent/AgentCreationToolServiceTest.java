package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.resource.creation.CreationEntity;
import com.zwbd.agentnexus.sdui.resource.creation.CreationLibraryService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AgentCreationToolServiceTest {
    private final CreationLibraryService library = mock(CreationLibraryService.class);
    private final AgentPresentationService presentation = mock(AgentPresentationService.class);
    private final AgentCreationToolService service = new AgentCreationToolService(library, presentation);

    private CreationEntity creation(String kind) {
        var entity = new CreationEntity();
        entity.setId("fixed-version"); entity.setSha256("hash"); entity.setKind(kind);
        entity.setContent(Map.of("repeat", 3, "frames", List.of(Map.of("duration_ms", 200, "pixels", List.of("#FF0000")))));
        when(library.require("fixed-version")).thenReturn(entity);
        return entity;
    }

    @Test
    void overridesPlaybackWithoutMutatingSavedVersionAndKeepsProvenance() {
        var saved = creation("light_sequence");
        when(presentation.executeCreationUse(anyMap(), anyString(), anyString(), anyString())).thenReturn(Map.of("ok", true, "creationId", "fixed-version", "contentSha256", "hash"));
        var result = service.execute("use_creation", Map.of("creationId", "fixed-version", "requestId", "play-1", "repeat", 0), false);
        verify(presentation).executeCreationUse(argThat(args -> args.get("creationId").equals("fixed-version")
                && args.get("repeat").equals(0) && !args.containsKey("sequence")), eq("light_sequence"), eq("fixed-version"), eq("hash"));
        assertThat(saved.getContent()).containsEntry("repeat", 3);
        assertThat(result).containsEntry("creationId", "fixed-version").containsEntry("contentSha256", "hash");
    }

    @Test
    void lightPreviewNeverDispatchesAndCanvasRejectsLightOverrides() {
        creation("light_sequence");
        assertThat(service.execute("preview_creation", Map.of("creationId", "fixed-version"), false))
                .containsEntry("confirmation", "preview_only");
        verifyNoInteractions(presentation);
        creation("canvas");
        assertThatThrownBy(() -> service.execute("use_creation", Map.of("creationId", "fixed-version", "requestId", "play-1", "repeat", 0), false))
                .hasMessageContaining("Canvas");
        verifyNoInteractions(presentation);
    }

    @Test
    void cannotSaveWhenAuthoringIsNotGranted() {
        assertThatThrownBy(() -> service.execute("save_creation", Map.of(), false)).hasMessageContaining("未授权");
        verifyNoInteractions(library, presentation);
    }
}
