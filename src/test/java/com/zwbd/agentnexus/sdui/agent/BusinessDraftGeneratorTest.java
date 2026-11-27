package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.ai.service.ModelRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BusinessDraftGeneratorTest {
    private final ModelRegistry models = mock(ModelRegistry.class);
    private final ChatModel model = mock(ChatModel.class);
    private final BusinessDraftGenerator generator = new BusinessDraftGenerator(models, new ObjectMapper());

    private void response(String value) {
        when(models.getModel("model")).thenReturn(model);
        when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage(value)))));
    }

    @Test
    void acceptsAJsonObjectFromTheConfiguredModel() {
        response("```json\n{\"id\":\"biz\",\"name\":\"candidate\"}\n```");
        assertThat(generator.generate("model", Map.of("currentDraft", Map.of("name", "unsaved"))))
                .containsEntry("name", "candidate");
        verify(model).call(argThat((Prompt prompt) -> prompt.getContents().contains("unsaved")));
    }

    @Test
    void rejectsProseTrailingTokensAndNonObjectOutput() {
        response("{\"name\":\"candidate\"} {\"name\":\"extra\"}");
        assertThatThrownBy(() -> generator.generate("model", Map.of())).isInstanceOf(IllegalArgumentException.class);
        response("[]");
        assertThatThrownBy(() -> generator.generate("model", Map.of())).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void anUnknownModelDoesNotStartAnExternalCall() {
        assertThatThrownBy(() -> generator.generate("missing", Map.of())).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(model);
    }
}
