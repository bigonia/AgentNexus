package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.agent.AgentOperationService;
import com.zwbd.agentnexus.sdui.resource.creation.ContentExecutionResult;
import com.zwbd.agentnexus.sdui.resource.creation.CreationExecutionService;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class WorkflowCreationTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final WorkflowV2Actions actions = mock(WorkflowV2Actions.class, CALLS_REAL_METHODS);
    private final CreationExecutionService executor = mock(CreationExecutionService.class);
    private final AgentDeviceService devices = mock(AgentDeviceService.class);
    private final CapabilityQueryService capabilities = mock(CapabilityQueryService.class);
    private final TerminalSceneService scenes = mock(TerminalSceneService.class);
    private final AgentOperationService agentOperations = mock(AgentOperationService.class);
    private final WorkflowV2Protocol protocol = new WorkflowV2Protocol(mapper, null, actions, devices, capabilities, null, null, null, null);
    private final CreationExecutionService.Resolved saved = new CreationExecutionService.Resolved("fixed", "light_sequence", "hash", Map.of("frames", List.of()));

    @BeforeEach
    void setup() {
        actions.setCreations(executor);
        ReflectionTestUtils.setField(actions, "scenes", scenes);
        ReflectionTestUtils.setField(actions, "operations", agentOperations);
        when(devices.ownsDevice("device")).thenReturn(true);
        when(capabilities.knownSchemaOf("device")).thenReturn(Optional.of(new CapabilitySchemaV2("lcd085.v3", "10", "board", List.of(),
                List.of(new CapabilitySchemaV2.ActionSpec("feedback.rgb.sequence.play", List.of(), List.of("request"))), null)));
        when(executor.resolve("fixed", "light_sequence", Map.of())).thenReturn(saved);
        when(scenes.businessPresentation(eq("device"), any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(1)).get());
        when(scenes.deviceOperation(eq("device"), anyBoolean(), any()))
                .thenAnswer(call -> ((Supplier<?>) call.getArgument(2)).get());
    }

    private ObjectNode definition() throws Exception {
        return (ObjectNode) mapper.readTree("""
                {"name":"作品示例","devices":{"local":"device"},"trigger":{"type":"external"},"actions":[
                  {"id":"effect","type":"call","device":"local","action":"light.sequence","with":{"creationId":"fixed"}}]}
                """);
    }

    @Test
    void reviewReportsFixedDependencyAndChecksDeviceBeforeExecution() throws Exception {
        var result = protocol.review(definition());
        assertThat(result).containsEntry("ok", true).containsEntry("creationDependencies", List.of(saved.reference()));
        verify(executor).preflight("device", saved, true);
        verifyNoInteractions(agentOperations);
        verify(executor, never()).execute(anyString(), any(), anyString(), any());
    }

    @Test
    void versionCannotBeDynamicallySelectedAndWrongTypeFailsReview() throws Exception {
        var definition = definition();
        ((ObjectNode) definition.path("actions").get(0).path("with")).set("creationId", mapper.readTree("{\"ref\":\"input.effect\"}"));
        definition.set("inputSchema", mapper.readTree("{\"type\":\"object\",\"properties\":{\"effect\":{\"type\":\"string\"}},\"required\":[\"effect\"]}"));
        assertThat(protocol.review(definition)).containsEntry("ok", false);
        when(executor.resolve("fixed", "light_sequence", Map.of())).thenThrow(new IllegalArgumentException("作品类型不匹配"));
        assertThat(protocol.review(definition())).containsEntry("ok", false);
        verify(executor, never()).execute(anyString(), any(), anyString(), any());
    }

    @Test
    void workflowUsesSharedExecutorInsteadOfAgentOperations() {
        when(executor.resolve("fixed", "light_sequence", Map.of("repeat", 0))).thenReturn(saved);
        when(executor.execute(eq("device"), eq(saved), eq("scene"), any())).thenReturn(ContentExecutionResult.success(saved.reference()));
        var result = actions.execute("light.sequence", "device", Map.of("creationId", "fixed", "repeat", 0), "scene");
        assertThat(result.ok()).isTrue(); assertThat(result.detail()).isEqualTo(saved.reference());
        verify(executor).execute(eq("device"), eq(saved), eq("scene"), any());
        verifyNoInteractions(agentOperations);
    }
}
