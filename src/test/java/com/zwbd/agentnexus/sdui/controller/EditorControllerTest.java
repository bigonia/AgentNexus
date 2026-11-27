package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.orchestration.edit.BusinessEditorResourceQueryService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class EditorControllerTest {

    @Test
    void editorDoesNotExposeImplicitlyPersistingMutationEndpoints() throws Exception {
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                new EditorController(mock(BusinessEditorResourceQueryService.class))).build();

        mvc.perform(delete("/api/v1/sdui/editor/businesses/business-1/flows/existing"))
                .andExpect(status().isNotFound());
    }
}
