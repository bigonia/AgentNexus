package com.zwbd.agentnexus.sdui.v2.display;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SectionViewResolverTest {

    private SectionViewResolver resolver;

    @BeforeEach
    void setUp() {
        resolver = new SectionViewResolver(new InMemoryPrimaryViewStore());
    }

    @Test
    void storesOnlyTheCompleteV2SectionShape() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("text", "hello");
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("sectionId", "main");
        section.put("sectionType", "text_section");
        section.put("fields", fields);
        section.put("pageId", "legacy-page");
        section.put("layout", "vertical_scroll");

        resolver.remember("dev-1", section, "scene-1");

        assertEquals(Map.of("sectionId", "main", "sectionType", "text_section", "fields", fields),
                resolver.current("dev-1").orElseThrow());
        assertEquals("scene-1", resolver.currentSceneId("dev-1").orElseThrow());
    }

    @Test
    void fieldOnlySnapshotUpdateRetainsActiveScene() {
        resolver.remember("dev-1", section("before"), "scene-1");

        resolver.remember("dev-1", section("after"));

        assertEquals("scene-1", resolver.currentSceneId("dev-1").orElseThrow());
        assertEquals("after", ((Map<?, ?>) resolver.current("dev-1").orElseThrow().get("fields")).get("text"));
    }

    @Test
    void fullReplacementWithoutSceneClearsSceneOwnership() {
        resolver.remember("dev-1", section("before"), "scene-1");

        resolver.remember("dev-1", section("after"), null);

        assertTrue(resolver.currentSceneId("dev-1").isEmpty());
    }

    @Test
    void forgetClearsSectionAndSceneTogether() {
        resolver.remember("dev-1", section("before"), "scene-1");

        resolver.forget("dev-1");

        assertTrue(resolver.current("dev-1").isEmpty());
        assertTrue(resolver.currentSceneId("dev-1").isEmpty());
    }

    @Test
    void emptySectionClearsSnapshot() {
        resolver.remember("dev-1", section("before"), "scene-1");

        resolver.remember("dev-1", Map.of(), "scene-2");

        assertFalse(resolver.current("dev-1").isPresent());
    }

    private static Map<String, Object> section(String text) {
        return Map.of("sectionId", "main", "sectionType", "text_section", "fields", Map.of("text", text));
    }
}
