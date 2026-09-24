package com.zwbd.agentnexus.sdui.event;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EventPayloadTest {

    @Test
    void validatesConfiguredPayloadConstraints() {
        EventRegistry registry = registry();

        EventRegistry.ValidationResult invalid = registry.validateCommand("rgb.effect.set", Map.of(
                "r", 300,
                "g", 0,
                "b", 0
        ));
        EventRegistry.ValidationResult valid = registry.validateCommand("rgb.effect.set", Map.of(
                "r", 255,
                "g", 0,
                "b", 0
        ));

        assertTrue(invalid.errors().stream().anyMatch(error -> error.message().contains("<= 255")));
        assertTrue(invalid.errors().stream().anyMatch(error -> "VALUE_OUT_OF_RANGE".equals(error.code())));
        assertTrue(valid.valid());
    }

    private EventRegistry registry() {
        EventCatalogLoader loader = new EventCatalogLoader();
        loader.load();
        EventRegistry registry = new EventRegistry(loader);
        registry.init();
        return registry;
    }
}
