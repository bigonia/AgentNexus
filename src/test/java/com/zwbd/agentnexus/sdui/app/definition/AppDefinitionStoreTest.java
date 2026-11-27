package com.zwbd.agentnexus.sdui.app.definition;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AppDefinitionStoreTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final AppDefinitionStore store = new AppDefinitionStore(jdbc, mapper);

    @AfterEach
    void clearContext() { GlobalContext.clear(); }

    @Test
    void staleRevisionFailsWithoutWritingHistoryOrReadingLatestRevision() {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "owner");
        var value = mapper.createObjectNode().put("name", "draft");
        assertThrows(OperationFailure.class, () -> store.save("app", 4, value));
        verify(jdbc).update(contains("WHERE id=? AND user_id=? AND revision=?"), eq(value.toString()), eq("app"), eq("owner"), eq(4));
        verifyNoMoreInteractions(jdbc);
    }

    @Test
    void successfulSavePreservesImmutableRevisionAndDetachedDefinition() {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "owner");
        var value = mapper.createObjectNode().put("name", "draft");
        when(jdbc.update(contains("UPDATE sdui_app"), eq(value.toString()), eq("app"), eq("owner"), eq(4))).thenReturn(1);
        var saved = store.save("app", 4, value);
        assertEquals(5, saved.revision());
        verify(jdbc).update(contains("INSERT INTO sdui_app_revision"), eq("app"), eq("owner"), eq(5), eq(value.toString()));
        value.put("name", "changed-after-save");
        assertEquals("draft", saved.definition().path("name").asText());
    }
}
