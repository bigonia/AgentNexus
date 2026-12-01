package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.app.api.AppAuthoringService;
import com.zwbd.agentnexus.sdui.app.external.AppExternalService;
import com.zwbd.agentnexus.sdui.app.installation.AppDeviceService;
import com.zwbd.agentnexus.sdui.app.installation.AppInstallationService;
import com.zwbd.agentnexus.sdui.app.runtime.AppRuntimeService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentMcpGatewayTest {
    private final AgentMcpService operations = mock(AgentMcpService.class);
    private final AgentPageToolService pages = mock(AgentPageToolService.class);
    private final AppAuthoringService apps = mock(AppAuthoringService.class, CALLS_REAL_METHODS);
    private final AppInstallationService installation = mock(AppInstallationService.class, CALLS_REAL_METHODS);
    private final AppRuntimeService runtime = mock(AppRuntimeService.class, CALLS_REAL_METHODS);
    private final AppExternalService external = mock(AppExternalService.class, CALLS_REAL_METHODS);
    private final AppDeviceService devices = mock(AppDeviceService.class, CALLS_REAL_METHODS);
    private final AgentMcpGateway gateway = new AgentMcpGateway(operations, pages, new AgentMcpGuide(),
            new AgentToolTransport(new ObjectMapper()), apps, installation, runtime);

    @BeforeEach
    void setup() {
        gateway.setAppExternal(external); gateway.setDeviceApps(devices);
        when(operations.tools()).thenReturn(List.of());
        when(operations.access()).thenReturn(new AgentMcpService.Access(true, true));
    }

    @Test void onlyFourTransportToolsArePublished() {
        assertThat(gateway.tools()).extracting(tool -> tool.get("name"))
                .containsExactly("nexus_guide", "nexus_discover", "nexus_read", "nexus_execute");
    }

    @Test void retiredEnginesCannotBeDiscoveredOrInvoked() {
        for (String name : List.of("workflow_save", "interaction_start", "studio_deploy_business", "workflow_external_grant")) {
            assertThatThrownBy(() -> gateway.execute("nexus_discover", Map.of("name", name))).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> gateway.execute("nexus_execute", Map.of("operation", name, "arguments", Map.of()))).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void grantsAreDiscoveredAndDispatchedWithExecutionPermission() {
        assertThat(gateway.execute("nexus_discover", Map.of("name", "app_external_grant"))).containsEntry("callVia", "nexus_execute");
        var args = Map.<String, Object>of("installationId", "install", "grantId", "grant");
        doReturn(Map.of("ok", true, "revoked", true)).when(external).execute("app_external_revoke", args);
        assertThat(gateway.execute("nexus_execute", Map.of("operation", "app_external_revoke", "arguments", args))).containsEntry("revoked", true);
    }

    @Test void revokingPermissionImmediatelyRemovesMutationTools() {
        gateway.execute("nexus_discover", Map.of("name", "app_external_grant"));
        when(operations.access()).thenReturn(new AgentMcpService.Access(true, false));
        assertThatThrownBy(() -> gateway.execute("nexus_discover", Map.of("name", "app_external_grant"))).isInstanceOf(IllegalArgumentException.class);
        assertThat(gateway.execute("nexus_discover", Map.of("name", "app_external_grants"))).containsEntry("callVia", "nexus_read");
    }

    @Test void readAndWriteEntryPointsCannotBeSwapped() {
        assertThatThrownBy(() -> gateway.execute("nexus_read", Map.of("operation", "app_control", "arguments", Map.of("installationId", "i", "action", "disable"))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test void unifiedCatalogPaginatesWithoutTruncatingRemainingTools() {
        var first = gateway.execute("nexus_discover", Map.of("group", "apps", "level", "custom"));
        assertThat((List<?>) first.get("operations")).hasSize(8);
        assertThat(first).containsEntry("nextOffset", 8);
        var next = gateway.execute("nexus_discover", Map.of("group", "apps", "level", "custom", "offset", 8));
        assertThat((List<?>) next.get("operations")).isNotEmpty();
    }

    @Test void guidanceUsesUnifiedNamesAndNoRetiredTopics() {
        var guide = new AgentMcpGuide();
        for (String topic : AgentMcpGuide.TOPICS) assertThat(guide.read(topic)).containsEntry("ok", true);
        assertThat(AgentMcpGuide.TOPICS).doesNotContain("workflow", "business", "interaction");
        assertThat(guide.read("apps").toString()).contains("app_install", "app_external_grant");
    }
}
