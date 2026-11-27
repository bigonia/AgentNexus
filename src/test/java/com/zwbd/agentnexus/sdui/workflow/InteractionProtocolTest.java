package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

class InteractionProtocolTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final InteractionProtocol protocol = new InteractionProtocol(mapper, mock(WorkflowV2Actions.class));

    private ObjectNode example() throws Exception {
        try (var input = getClass().getResourceAsStream("/workflow/interaction-intercom-example.json")) {
            return (ObjectNode) mapper.readTree(input);
        }
    }

    @Test void validatesIntercomWithoutRealDevicesOrRecipientInstallation() throws Exception {
        assertThat(protocol.review(example())).containsEntry("ok", true).containsEntry("deviceCompatibilityChecked", false);
    }

    @Test void rejectsRecursiveOperationsAndUndeclaredHandlers() throws Exception {
        var definition = example();
        ((ObjectNode) definition.path("operations")).set("record", mapper.readTree("[{\"operation\":\"record\"}]"));
        assertThat(protocol.review(definition)).containsEntry("ok", false);
        definition = example();
        ((ObjectNode) definition.path("handlers")).set("missing.confirm", mapper.readTree("[{\"action\":\"view.return\"}]"));
        assertThat(protocol.review(definition)).containsEntry("ok", false);
    }

    @Test void rejectsRawCommandsAndArbitraryDataReferences() throws Exception {
        var definition = example();
        ((ObjectNode) definition.path("handlers")).set("receive", mapper.readTree("[{\"action\":\"system.reset\"}]"));
        assertThat(protocol.review(definition)).containsEntry("ok", false);
        assertThatThrownBy(() -> protocol.resolve(mapper.readTree("{\"ref\":\"event.payload.missing\"}"), Map.of("payload", Map.of())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(protocol.resolve(mapper.readTree("{\"text\":{\"ref\":\"event.payload.message\"}}"), Map.of("payload", Map.of("message", "hello"))))
                .isEqualTo(Map.of("text", "hello"));
    }
}
