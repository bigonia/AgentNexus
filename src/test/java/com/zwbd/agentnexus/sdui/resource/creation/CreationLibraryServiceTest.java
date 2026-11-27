package com.zwbd.agentnexus.sdui.resource.creation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentCanvasRenderer;
import com.zwbd.agentnexus.sdui.agent.AgentLightSequenceService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CreationLibraryServiceTest {
    private final CreationRepository repository = mock(CreationRepository.class);
    private final CreationLibraryService library = new CreationLibraryService(repository, new ObjectMapper(),
            mock(AgentCanvasRenderer.class), mock(AgentLightSequenceService.class));

    @BeforeEach
    void owner() {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "owner");
        when(repository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
    }
    @AfterEach
    void clear() { GlobalContext.clear(); }

    @Test
    void savedVersionDoesNotShareMutableInputAndRetryUsesCanonicalContent() {
        var content = new LinkedHashMap<String, Object>(Map.of("text", "hello", "resolution", 128));
        var first = library.save("request", "drawing", "canvas", content, null);
        var captor = ArgumentCaptor.forClass(CreationEntity.class);
        verify(repository).saveAndFlush(captor.capture());
        var saved = captor.getValue();
        content.put("text", "changed");
        assertThat(saved.getContent()).containsEntry("text", "hello");
        when(repository.findByRequestIdAndUserId("request", "owner")).thenReturn(Optional.of(saved));
        assertThat(library.save("request", "drawing", "canvas", Map.of("resolution", 128, "text", "hello"), null))
                .containsEntry("creationId", first.get("creationId"));
        assertThatThrownBy(() -> library.save("request", "drawing", "canvas", content, null))
                .hasMessageContaining("requestId");
        verify(repository, times(1)).saveAndFlush(any());
    }

    @Test
    void readingAndDerivingAlwaysUseCurrentOwner() {
        assertThatThrownBy(() -> library.require("foreign")).hasMessageContaining("不属于当前用户");
        assertThatThrownBy(() -> library.save("new", "drawing", "canvas", Map.of("text", "hello"), "foreign"))
                .hasMessageContaining("不属于当前用户");
        verify(repository, times(2)).findByIdAndUserId("foreign", "owner");
        verify(repository, never()).saveAndFlush(any());
    }
}
