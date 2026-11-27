package com.zwbd.agentnexus.sdui.v2;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class V2DeviceCapabilityAdapterTest {

    @Test
    void projectsOnlyOrchestrationCapabilitiesAndPreservesBindingAndUiFacts() {
        CapabilityQueryService source = mock(CapabilityQueryService.class);
        CapabilitySchemaV2 schema = new CapabilitySchemaV2("2", "1", "board",
                List.of(),
                List.of(new CapabilitySchemaV2.ActionSpec("button.press", List.of(
                        new CapabilitySchemaV2.ParamSpec("count", "int", true, 1, 4, null)),
                        List.of("binding"))),
                new CapabilitySchemaV2.Surface(null,
                        new CapabilitySchemaV2.UiSpec(List.of("menu_section"), List.of("section"),
                                Map.of("button.plus.short_press", "focus_next")),
                        null, null, null));
        when(source.knownSchemaOf("dev-1")).thenReturn(Optional.of(schema));
        V2DeviceCapabilityAdapter adapter = new V2DeviceCapabilityAdapter(source);

        DeviceCapabilities result = adapter.capabilitiesOf("dev-1").orElseThrow();
        assertTrue(result.action("button.press").usableInBinding());
        assertEquals(new DeviceCapabilities.Parameter("count", "int", true, 1, 4, null),
                result.action("button.press").params().get(0));
        assertEquals(List.of("menu_section"), result.surface().ui().sectionTypes());
        assertEquals(Map.of("button.plus.short_press", "focus_next"),
                result.surface().ui().menuNativeInput());
        assertFalse(adapter.capabilitiesOf("unknown").isPresent());
    }
}
