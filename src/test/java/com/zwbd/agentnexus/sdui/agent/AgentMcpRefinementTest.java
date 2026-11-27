package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.workflow.WorkflowV2AgentService;
import com.zwbd.agentnexus.sdui.workflow.WorkflowV2Runtime;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentMcpRefinementTest {
    @Test
    @SuppressWarnings("unchecked")
    void volumeSettingUsesExistingDeviceControlWithoutPlayingOrChangingForeground() {
        var presentation = mock(AgentPresentationService.class, CALLS_REAL_METHODS);
        var device = mock(AgentDeviceService.class);
        var operation = mock(AgentOperationService.class);
        var pending = mock(AgentPresentationOperations.class);
        ReflectionTestUtils.setField(presentation, "mapper", new ObjectMapper());
        ReflectionTestUtils.setField(presentation, "devices", device);
        ReflectionTestUtils.setField(presentation, "operations", operation);
        ReflectionTestUtils.setField(presentation, "pending", pending);
        when(device.ownsDevice("device")).thenReturn(true);
        when(operation.setVolume("agent", "device", 5)).thenReturn(AgentOperationService.AgentResult.ok("set_volume", "device", Map.of()));
        when(pending.submit(eq("set_volume"), anyMap(), any())).thenAnswer(invocation ->
                ((Function<AgentPresentationOperations.Operation, Map<String, Object>>) invocation.getArgument(2)).apply(null));
        var result = presentation.execute("set_volume", Map.of("deviceId", "device", "requestId", "volume5", "value", 5));
        assertThat(result).containsEntry("ok", true).containsEntry("requestedValue", 5).containsEntry("readbackSupported", false)
                .containsEntry("confirmation", "terminal_acknowledged");
        verify(operation).setVolume("agent", "device", 5);
        verifyNoMoreInteractions(operation);
        assertThatThrownBy(() -> presentation.execute("set_volume", Map.of("deviceId", "device", "requestId", "invalid", "value", 101)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void volumeDiscoveryAndExecutionRequireCurrentExecutionGrant() {
        var presentation = mock(AgentPresentationService.class, CALLS_REAL_METHODS);
        var service = spy(new AgentMcpService(presentation, mock(WorkflowV2AgentService.class),
                mock(com.zwbd.agentnexus.sdui.workflow.InteractionAgentService.class),
                mock(com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingAgentService.class),
                mock(com.zwbd.agentnexus.security.AgentTokenService.class), new AgentToolTransport(new ObjectMapper()), mock(AgentCreationToolService.class)));
        doReturn(new AgentMcpService.Access(false, false)).when(service).access();
        assertThat(service.tools()).noneMatch(t -> "set_volume".equals(t.get("name")));
        assertThatThrownBy(() -> service.execute("set_volume", Map.of())).isInstanceOf(AgentDeploymentService.OperationFailure.class);
        doReturn(new AgentMcpService.Access(false, true)).when(service).access();
        assertThat(service.tools()).anyMatch(t -> "set_volume".equals(t.get("name")));
    }

    @Test
    void applicationListPaginatesWithoutFrozenDefinitionsOrEventHistory() {
        var runtime = mock(WorkflowV2Runtime.class);
        var workflows = mock(WorkflowV2AgentService.class, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(workflows, "runtime", runtime);
        ReflectionTestUtils.setField(workflows, "mapper", new ObjectMapper());
        when(runtime.listApps("device")).thenReturn(IntStream.range(0, 9).mapToObj(i -> Map.of(
                "workflowId", "app" + i, "installationState", "blocked", "recoveryError", "offline", "recentEvents", List.of("large event"),
                "deployment", Map.of("revision", 6, "workflowRevision", 4, "defaultApp", true,
                        "definition", Map.of("name", "Application", "actions", List.of("large definition"))))).toList());
        var result = (Map<?, ?>) workflows.execution("workflow_apps_list", Map.of("deviceId", "device"));
        assertThat(result.get("total")).isEqualTo(9);
        assertThat(result.get("nextOffset")).isEqualTo(8);
        var apps = (List<?>) result.get("apps");
        assertThat(apps).hasSize(8);
        assertThat(apps.toString()).contains("blocked", "offline", "revision=6", "workflowRevision=4")
                .doesNotContain("large definition", "recentEvents", "definition=");
        var last = (Map<?, ?>) workflows.execution("workflow_apps_list", Map.of("deviceId", "device", "offset", 8));
        assertThat((List<?>) last.get("apps")).hasSize(1);
        assertThat(last.containsKey("nextOffset")).isFalse();
    }
}
