package com.zwbd.agentnexus.sdui.v2.debug;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class DebugOperationCatalogTest {
    private final DebugOperationCatalog catalog = new DebugOperationCatalog();
    private final CapabilityManagementQuery capabilities = mock(CapabilityManagementQuery.class);

    private void declare(String... names) {
        when(capabilities.actions("device")).thenReturn(java.util.Arrays.stream(names)
                .map(name -> new CapabilityManagementQuery.ActionProjection(name, List.of("request"), false,
                        true, List.of(), null, List.of())).toList());
    }

    @Test
    void rawBusinessNegotiationAndUnknownCommandsAreNeverDebugOperations() {
        declare("business.reset", "device.schema.get", "storage.format", "system.brightness.set", "unknown.command");
        assertThat(catalog.available(capabilities, "device")).extracting(DebugOperationCatalog.Operation::name)
                .containsExactly("debug.brightness.set", "debug.storage.format");
        for (String name : List.of("business.reset", "device.schema.get", "storage.format", "system.brightness.set",
                "unknown.command", "debug.business.reset", "debug.unknown")) {
            assertThatThrownBy(() -> catalog.validate(name, Map.of(), capabilities, "device"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void executionRequiresCurrentSupportAndExactTypedPlatformParameters() {
        declare("system.brightness.set");
        assertThat(catalog.validate("debug.brightness.set", Map.of("value", 50), capabilities, "device").command())
                .isEqualTo("system.brightness.set");
        for (Map<String, Object> params : List.<Map<String, Object>>of(Map.of(), Map.of("value", "50"),
                Map.of("value", 0.5), Map.of("value", 101), Map.of("value", -1),
                Map.of("value", 50, "command", "business.reset"))) {
            assertThatThrownBy(() -> catalog.validate("debug.brightness.set", params, capabilities, "device"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        declare();
        assertThatThrownBy(() -> catalog.validate("debug.brightness.set", Map.of("value", 50), capabilities, "device"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
