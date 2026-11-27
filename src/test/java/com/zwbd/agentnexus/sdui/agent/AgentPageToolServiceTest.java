package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.device.LuaDeploymentService;
import com.zwbd.agentnexus.sdui.v2.display.DevicePageCatalogService;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentPageToolServiceTest {
    private final com.zwbd.agentnexus.sdui.scene.HomeExecutionService home = mock(com.zwbd.agentnexus.sdui.scene.HomeExecutionService.class);
    private final ResourceCatalogService resources = mock(ResourceCatalogService.class);
    private final LuaDeploymentService deployments = mock(LuaDeploymentService.class);
    private final DevicePageCatalogService pages = mock(DevicePageCatalogService.class);
    private final AgentPageToolService service = new AgentPageToolService(home, resources, deployments, pages,
            new AgentToolTransport(new ObjectMapper().findAndRegisterModules()),
            mock(com.zwbd.agentnexus.sdui.preview.LuaAuthoringContextService.class),
            mock(com.zwbd.agentnexus.sdui.preview.LuaPreviewService.class),
            mock(com.zwbd.agentnexus.sdui.preview.LuaPreviewPublicationService.class), new ObjectMapper());

    @Test
    void hookAcceptsEpochMillisecondsWithoutIntegerTruncation() {
        long started = System.currentTimeMillis();
        when(home.report(eq("device"), any())).thenReturn(Map.of("ok", true, "displayed", true));
        service.execute("page_report_execution", Map.of("deviceId", "device", "sessionId", "session", "turnId", "turn", "startedAt", started, "state", "started"));
        verify(home).report("device", new com.zwbd.agentnexus.sdui.scene.HomeExecutionService.Report("session", "turn", started, "started", null));
    }

    @Test
    void sourceChunksPreserveUnicodeAndProvideContinuation() throws Exception {
        when(resources.readLuaSource("module")).thenReturn("a😀中文b");
        var result = service.execute("page_get_module", Map.of("resourceId", "module", "offset", 1, "count", 2));
        assertThat(result).containsEntry("source", "😀中").containsEntry("nextOffset", 3).containsEntry("total", 5);
        var last = service.execute("page_get_module", Map.of("resourceId", "module", "offset", 3));
        assertThat(last).containsEntry("source", "文b").doesNotContainKey("nextOffset");
    }

    @Test
    void pageCatalogOnlyExposesFieldsForSelectedPage() {
        var catalog = new DevicePageCatalogService.Catalog("device", "schema", false, "cached_snapshot", null,
                IntStream.range(0, 10).mapToObj(i -> new DevicePageCatalogService.Page("custom.page" + i,
                        "Page " + i, "custom", "ready", null, "unknown", false, "hash", "", List.of(), Map.of())).toList());
        when(pages.catalog("device")).thenReturn(catalog);
        var summary = service.execute("page_list", Map.of("deviceId", "device"));
        assertThat(summary).containsEntry("total", 10).containsEntry("nextOffset", 8).containsEntry("observation", "cached_snapshot");
        var listed = (List<?>)summary.get("pages");
        assertThat(listed).hasSize(8);
        assertThat(((Map<?, ?>)listed.get(0)).get("fields")).isNull();
        var detail = service.execute("page_list", Map.of("deviceId", "device", "sectionType", "custom.page9"));
        var selected = (List<?>)detail.get("pages");
        assertThat(selected).hasSize(1);
        assertThat(((Map<?, ?>)selected.get(0)).get("fields")).isNotNull();
    }

    @Test
    void rejectsMalformedRequestIdBeforeSubmittingDeployment() {
        assertThatThrownBy(() -> service.execute("page_deploy", Map.of("deviceId", "device", "mode", "native", "requestId", "bad id!!")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("格式");
        verifyNoInteractions(deployments);
    }

    @Test
    void deploymentListOmitsDiagnosticsButExactLookupPreservesThem() {
        var diagnostic = new ObjectMapper().valueToTree(Map.of("state", Map.of("custom_sections", List.of("full fields"))));
        var release = new com.zwbd.agentnexus.sdui.resource.device.LuaDeploymentStore.Deployment("release",
                "user", "device", "request", "resource", "hash", "Page", "runtime_failed", null, null, null, diagnostic, diagnostic, "module failed",
                null, null, java.time.Instant.now(), java.time.Instant.now());
        when(deployments.history("device")).thenReturn(List.of(release));
        when(deployments.get("device", "release")).thenReturn(release);
        var result = service.execute("page_deployments", Map.of("deviceId", "device"));
        assertThat(result.toString()).contains("runtime_failed", "module failed").doesNotContain("custom_sections", "full fields");
        var detail = service.execute("page_deployments", Map.of("deviceId", "device", "deploymentId", "release"));
        assertThat(detail).containsEntry("ok", false).containsKey("observation").containsKey("lastCommand");
    }

    @Test
    void exactDeploymentQueryDoesNotSearchOnlyRecentHistory() {
        var release = new com.zwbd.agentnexus.sdui.resource.device.LuaDeploymentStore.Deployment("old-deployment",
                "user", "device", "request", "resource", "hash", "Page", "active", null, null, null, null, null, null,
                null, null, java.time.Instant.now(), java.time.Instant.now());
        when(deployments.get("device", "old-deployment")).thenReturn(release);
        assertThat(service.execute("page_deployments", Map.of("deviceId", "device", "deploymentId", "old-deployment")))
                .containsEntry("state", "active").containsEntry("ok", true).doesNotContainKey("error");
        verify(deployments).get("device", "old-deployment");
        verify(deployments, never()).history(anyString());
    }
}
