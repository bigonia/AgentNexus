package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.orchestration.contract.ActionCatalog;
import com.zwbd.agentnexus.sdui.capability.contract.TriggerSourceCatalog;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BusinessCatalogControllerTest {

    @Test
    void catalogEndpointsSerializeTypedTemplateTriggerAndActionProjections() throws Exception {
        UiTemplateCatalog templates = mock(UiTemplateCatalog.class);
        ActionCatalog actions = mock(ActionCatalog.class);
        TriggerSourceCatalog triggers = mock(TriggerSourceCatalog.class);
        UiTemplateCatalog.Template text = new UiTemplateCatalog.Template("text", "Text", false,
                List.of(), Map.of("maxBytes", 128));
        when(templates.all()).thenReturn(Map.of("text", text));
        when(actions.platformActionNames()).thenReturn(Set.of("ai.stt"));
        when(triggers.sources()).thenReturn(List.of(new TriggerSourceCatalog.Source("button", "btn:")));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(
                new BusinessCatalogController(templates, actions, triggers)).build();

        mvc.perform(get("/api/v1/sdui/catalog"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sections.text.type").value("text"))
                .andExpect(jsonPath("$.data.triggers[0].source").value("button"))
                .andExpect(jsonPath("$.data.triggers[0].idPrefix").value("btn:"))
                .andExpect(jsonPath("$.data.actions[0]").value("ai.stt"));
        mvc.perform(get("/api/v1/sdui/catalog/triggers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].source").value("button"));
        mvc.perform(get("/api/v1/sdui/catalog/sections"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.text.constraints.maxBytes").value(128));
    }
}
