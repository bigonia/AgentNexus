package com.zwbd.agentnexus.sdui.v2;

import com.zwbd.agentnexus.sdui.v2.display.V2SectionCatalog;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class V2UiTemplateCatalogAdapterTest {

    @Test
    void projectsCanonicalTemplatesWithoutChangingOrderOrNestedFieldMetadata() {
        V2SectionCatalog source = new V2SectionCatalog();
        V2UiTemplateCatalogAdapter adapter = new V2UiTemplateCatalogAdapter(source,
                org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.v2.display.DevicePageCatalogService.class),
                org.mockito.Mockito.mock(com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService.class));

        assertEquals(new ArrayList<>(source.allTypes()), new ArrayList<>(adapter.all().keySet()));
        assertTrue(adapter.isValidType("menu_section"));
        var menu = adapter.get("menu_section").orElseThrow();
        assertTrue(menu.interactive());
        var items = menu.displayFields().stream().filter(field -> field.name().equals("items"))
                .findFirst().orElseThrow();
        assertEquals(List.of("label", "token"), items.children().stream()
                .map(com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog.Field::name).toList());
        assertEquals(95, items.children().get(1).max());
    }
}
