package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentMcpGatewayTest {
    private final AgentMcpService operations = mock(AgentMcpService.class);
    private final AgentPageToolService pages = mock(AgentPageToolService.class);
    private final BusinessAuthoringService authoring = mock(BusinessAuthoringService.class);
    private final AgentDeploymentService deployment = mock(AgentDeploymentService.class);
    private final com.zwbd.agentnexus.sdui.app.api.AppAuthoringService apps = mock(com.zwbd.agentnexus.sdui.app.api.AppAuthoringService.class);
    private final com.zwbd.agentnexus.sdui.app.installation.AppInstallationService appInstallation =
            mock(com.zwbd.agentnexus.sdui.app.installation.AppInstallationService.class);
    private final com.zwbd.agentnexus.sdui.app.runtime.AppRuntimeService appRuntime =
            mock(com.zwbd.agentnexus.sdui.app.runtime.AppRuntimeService.class);
    private final AgentMcpGateway gateway = new AgentMcpGateway(operations, pages, new AgentMcpGuide(), authoring,
            deployment, new AgentToolTransport(new ObjectMapper()), apps, appInstallation, appRuntime);

    @BeforeEach
    void configure() {
        when(operations.access()).thenReturn(new AgentMcpService.Access(false, false));
        when(operations.tools()).thenReturn(List.of(operation("list_devices", true), operation("show_content", false)));
    }

    @Test
    void exposesFixedSurfaceAndOnlyDisclosesSchemaForNamedOperation() {
        assertThat(gateway.tools()).extracting(t -> t.get("name"))
                .containsExactly("nexus_guide", "nexus_discover", "nexus_read", "nexus_execute");
        assertThat(gateway.execute("nexus_discover", Map.of())).containsKey("groups").doesNotContainKey("operations");
        var summary = gateway.execute("nexus_discover", Map.of("query", "devices"));
        assertThat(((List<?>) summary.get("operations")).get(0).toString()).doesNotContain("inputSchema");
        var detail = gateway.execute("nexus_discover", Map.of("name", "list_devices"));
        assertThat(detail).containsEntry("callVia", "nexus_read");
        assertThat(((Map<?, ?>) detail.get("operation")).get("inputSchema")).isNotNull();
    }

    @Test
    void separatesSimpleUseReuseAndCustomWithoutHidingNamedContracts() {
        when(operations.tools()).thenReturn(List.of(operation("set_light", false), operation("list_creations", true), operation("play_light_sequence", false)));
        assertThat(gateway.execute("nexus_discover", Map.of("group", "notification")).toString())
                .contains("set_light").doesNotContain("play_light_sequence");
        var reused = (List<?>) gateway.execute("nexus_discover", Map.of("level", "reuse", "group", "creations")).get("operations");
        assertThat(reused).hasSize(1);
        assertThat(((Map<?, ?>) reused.get(0)).containsKey("inputSchema")).isFalse();
        assertThat(gateway.execute("nexus_discover", Map.of("level", "custom", "group", "notification")).toString())
                .contains("play_light_sequence");
        assertThat(gateway.execute("nexus_discover", Map.of("name", "play_light_sequence")))
                .containsEntry("callVia", "nexus_execute");
    }

    @Test
    void readEntryRejectsMutationBeforeCallingService() {
        assertThatThrownBy(() -> gateway.execute("nexus_read", Map.of("operation", "show_content", "arguments", Map.of())))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("nexus_execute");
        verify(operations, never()).execute(anyString(), anyMap());
    }

    @Test
    void executionRechecksPermissionAfterDiscovery() {
        when(pages.authoringTools()).thenReturn(List.of(operation("page_create_module", false)));
        when(operations.access()).thenReturn(new AgentMcpService.Access(true, false));
        gateway.execute("nexus_discover", Map.of("name", "page_create_module"));
        when(operations.access()).thenReturn(new AgentMcpService.Access(false, false));
        assertThatThrownBy(() -> gateway.execute("nexus_execute", Map.of("operation", "page_create_module", "arguments", Map.of())))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("未授权");
        verify(pages, never()).execute(anyString(), anyMap());
    }

    @Test
    void unifiedAppDiscoveryAndInvocationUseCurrentAuthoringGrant() {
        when(apps.tools()).thenReturn(List.of(operation("app_review", true), operation("app_save", false)));
        when(operations.access()).thenReturn(new AgentMcpService.Access(true, false));
        assertThat(gateway.execute("nexus_discover", Map.of("group", "apps", "level", "custom")).toString()).contains("app_review", "app_save");
        when(apps.execute("app_review", Map.of())).thenReturn(Map.of("ok", true, "phase", "draft"));
        assertThat(gateway.execute("nexus_read", Map.of("operation", "app_review", "arguments", Map.of()))).containsEntry("phase", "draft");
        when(operations.access()).thenReturn(new AgentMcpService.Access(false, true));
        assertThatThrownBy(() -> gateway.execute("nexus_execute", Map.of("operation", "app_save", "arguments", Map.of())))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("未授权");
        verify(apps, never()).execute(eq("app_save"), anyMap());
    }

    @Test
    void checksNestedArgumentsBeforeCallingServiceAndPreservesResult() {
        assertThatThrownBy(() -> gateway.execute("nexus_read", Map.of("operation", "list_devices", "arguments", Map.of("unexpected", true))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("未知参数");
        var result = Map.<String, Object>of("ok", false, "state", "unknown", "detail", Map.of("confirmation", "timeout"));
        when(operations.execute("list_devices", Map.of())).thenReturn(result);
        assertThat(gateway.execute("nexus_read", Map.of("operation", "list_devices", "arguments", Map.of()))).isSameAs(result);
    }

    @Test
    void paginatesSummariesAndKeepsStudioNamesSeparate() {
        when(operations.access()).thenReturn(new AgentMcpService.Access(true, false));
        when(authoring.tools()).thenReturn(java.util.stream.IntStream.range(0, 12)
                .mapToObj(i -> operation("business_" + i, true)).toList());
        var first = gateway.execute("nexus_discover", Map.of("group", "business", "level", "custom"));
        assertThat((List<?>)first.get("operations")).hasSize(8);
        assertThat(first).containsEntry("total", 12).containsEntry("nextOffset", 8);
        var last = gateway.execute("nexus_discover", Map.of("group", "business", "level", "custom", "offset", 8));
        assertThat((List<?>)last.get("operations")).hasSize(4);
        assertThat(last).doesNotContainKey("nextOffset");
        assertThat(gateway.execute("nexus_discover", Map.of("name", "studio_business_0"))).containsEntry("callVia", "nexus_read");
    }

    @Test
    void everyGuideTopicIsSelfContainedAndDescribesFrozenInteractionBoundary() {
        var guide = new AgentMcpGuide();
        for (String topic : AgentMcpGuide.TOPICS) assertThat(guide.read(topic)).containsEntry("ok", true).containsKey("nextAction");
        assertThat(guide.read("interaction").toString()).contains("interaction_frozen", "terminal_support_required");
    }

    @Test
    void measuresInitialCatalogAndWorkflowSectionPayloadsUsingProductionMetadata() throws Exception {
        var mapper = new ObjectMapper();
        var workflows = mock(com.zwbd.agentnexus.sdui.workflow.WorkflowV2AgentService.class, CALLS_REAL_METHODS);
        var processing = mock(com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingAgentService.class, CALLS_REAL_METHODS);
        var presentation = mock(AgentPresentationService.class, CALLS_REAL_METHODS);
        var previous = new java.util.ArrayList<>(presentation.tools());
        previous.addAll(workflows.authoringTools()); previous.addAll(workflows.executionTools());
        previous.addAll(processing.authoringTools()); previous.addAll(processing.executionTools());
        int before = mapper.writeValueAsBytes(previous).length;
        int after = mapper.writeValueAsBytes(gateway.tools()).length;
        assertThat(after).isLessThan(before / 4);
        org.springframework.test.util.ReflectionTestUtils.setField(workflows, "mapper", mapper);
        var overview = (Map<?, ?>)workflows.author("workflow_get_contract", Map.of());
        assertThat(overview.get("definitionSchema")).isNull();
        assertThat(overview.get("templates")).isNull();
        assertThat(overview.get("example")).isNull();
        var schema = (Map<?, ?>)workflows.author("workflow_get_contract", Map.of("section", "schema"));
        assertThat(schema.get("definitionSchema")).isNotNull();
        assertThat(schema.get("actions")).isNull();
        System.out.println("MCP catalog budget: previousTools=" + previous.size() + ", previousUtf8Bytes=" + before
                + ", gatewayTools=" + gateway.tools().size() + ", gatewayUtf8Bytes=" + after);
    }

    @Test
    void exposesAllAuthorizedProductionGroupsWithoutNameCollisions() {
        when(apps.tools()).thenCallRealMethod();
        var workflows = mock(com.zwbd.agentnexus.sdui.workflow.WorkflowV2AgentService.class, CALLS_REAL_METHODS);
        var processing = mock(com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingAgentService.class, CALLS_REAL_METHODS);
        var presentation = mock(AgentPresentationService.class, CALLS_REAL_METHODS);
        var pageMetadata = mock(AgentPageToolService.class, CALLS_REAL_METHODS);
        var businessMetadata = mock(BusinessAuthoringService.class, CALLS_REAL_METHODS);
        var deploymentMetadata = mock(AgentDeploymentService.class, CALLS_REAL_METHODS);
        org.springframework.test.util.ReflectionTestUtils.setField(businessMetadata, "workflowV2", workflows);
        org.springframework.test.util.ReflectionTestUtils.setField(deploymentMetadata, "workflowV2", workflows);
        var all = new java.util.ArrayList<>(presentation.tools());
        all.addAll(workflows.authoringTools()); all.addAll(workflows.executionTools());
        all.addAll(processing.authoringTools()); all.addAll(processing.executionTools());
        when(operations.tools()).thenReturn(all);
        when(operations.access()).thenReturn(new AgentMcpService.Access(true, true));
        var pageAuthoring = pageMetadata.authoringTools();
        var pageExecution = pageMetadata.executionTools();
        var businessTools = businessMetadata.tools();
        var deploymentTools = deploymentMetadata.tools();
        when(pages.authoringTools()).thenReturn(pageAuthoring);
        when(pages.executionTools()).thenReturn(pageExecution);
        when(authoring.tools()).thenReturn(businessTools);
        when(deployment.tools()).thenReturn(deploymentTools);
        var names = new java.util.HashSet<>();
        var groups = (Map<?, ?>)gateway.execute("nexus_discover", Map.of("level", "all")).get("groups");
        for (Object group : groups.keySet()) {
            int offset = 0;
            do {
                var page = gateway.execute("nexus_discover", Map.of("group", group, "level", "all", "offset", offset));
                for (Object item : (List<?>)page.get("operations")) assertThat(names.add(((Map<?, ?>)item).get("name"))).isTrue();
                if (!(page.get("nextOffset") instanceof Integer next)) break;
                offset = next;
            } while (true);
        }
        assertThat(names).contains("app_contract", "app_review", "app_save", "app_get", "app_list", "page_create_module", "page_restart", "studio_save_business", "studio_deploy_business", "workflow_save", "processing_complete");
        assertThat(names.size()).isEqualTo(gateway.execute("nexus_discover", Map.of("level", "all")).get("total"));
        System.out.println("MCP authorized operation count: " + names.size() + "; groups=" + groups);
    }

    @Test
    void studioRunUsesItsOwnQueryAndFailureSemantics() {
        when(operations.access()).thenReturn(new AgentMcpService.Access(false, true));
        when(deployment.tools()).thenReturn(List.of(operation("get_run", true)));
        when(deployment.execute("get_run", Map.of())).thenReturn(Map.of("runId", "run", "status", "unknown", "terminal", true));
        var result = gateway.execute("nexus_read", Map.of("operation", "studio_get_run", "arguments", Map.of()));
        assertThat(result).containsEntry("ok", false);
        assertThat(result.get("nextAction").toString()).doesNotContain("workflow_get_run");
    }

    @Test
    void successfulStudioDeletionDoesNotSuggestQueryingDeletedDeployment() {
        when(operations.access()).thenReturn(new AgentMcpService.Access(false, true));
        when(deployment.tools()).thenReturn(List.of(operation("delete_deployment", false)));
        when(deployment.execute("delete_deployment", Map.of())).thenReturn(Map.of("deploymentId", "deleted", "deleted", true));
        var result = gateway.execute("nexus_execute", Map.of("operation", "studio_delete_deployment", "arguments", Map.of()));
        assertThat(result).containsEntry("ok", true);
        assertThat(result.get("nextAction").toString()).contains("无需再查询").doesNotContain("studio_get_deployment");
    }

    private static Map<String, Object> operation(String name, boolean readOnly) {
        return Map.of("name", name, "description", name, "inputSchema", Map.of("type", "object", "properties", Map.of(), "additionalProperties", false),
                "annotations", Map.of("readOnlyHint", readOnly));
    }
}
