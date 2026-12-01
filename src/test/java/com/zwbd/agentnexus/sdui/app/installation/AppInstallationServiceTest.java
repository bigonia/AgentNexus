package com.zwbd.agentnexus.sdui.app.installation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.app.definition.AppDefinitionStore;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AppInstallationServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private AppDefinitionStore definitions;
    private AppInstallationStore installations;
    private AgentDeviceService devices;
    private CapabilityQueryService capabilities;
    private AppInstallationService service;
    private JsonNode example;
    private AppTerminalService terminal;

    @BeforeEach
    void setUp() throws Exception {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "owner");
        definitions = mock(AppDefinitionStore.class);
        installations = mock(AppInstallationStore.class);
        devices = mock(AgentDeviceService.class);
        capabilities = mock(CapabilityQueryService.class);
        service = new AppInstallationService(definitions, installations, devices, capabilities, mapper);
        terminal = mock(AppTerminalService.class);
        service.setTerminal(terminal);
        try (var stream = getClass().getResourceAsStream("/app/app-example.json")) { example = mapper.readTree(stream); }
        when(definitions.get("app-1", null)).thenReturn(new AppDefinitionStore.Definition("app-1", 3, example));
        when(devices.ownsDevice("device-1")).thenReturn(true);
        when(capabilities.schemaOf("device-1")).thenReturn(Optional.of(schema("text_section", "menu_section")));
        when(installations.roleBindings(any())).thenReturn(Map.of("local", "device-1"));
        when(installations.devices("inst-1")).thenReturn(List.of(new AppInstallationStore.DeviceState("device-1", "local", "ready", null)));
    }

    @AfterEach
    void clear() { GlobalContext.clear(); }

    private static CapabilitySchemaV2 schema(String... sectionTypes) {
        var surface = new CapabilitySchemaV2.Surface(new CapabilitySchemaV2.ScreenSpec(128, 128, false),
                new CapabilitySchemaV2.UiSpec(List.of(sectionTypes), List.of("template", "image", "canvas"), Map.of()),
                null, null, null);
        return new CapabilitySchemaV2("lcd085.v3", "10", "board", List.of(), List.of(), surface);
    }

    private AppInstallationStore.Installation installed(boolean enabled, String status, String... deviceStatus) {
        return new AppInstallationStore.Installation("inst-1", "app-1", 3, mapper.valueToTree(Map.of("local", "device-1")),
                enabled, status, mapper.createObjectNode());
    }

    private void stubCreate(List<AppInstallationStore.DeviceState> deviceStates) {
        when(installations.create(isNull(), eq("owner"), eq("app-1"), eq(3), isNull(), eq(Map.of("local", "device-1")), any(), eq(deviceStates)))
                .thenReturn(installed(true, "installed"));
        when(installations.devices("inst-1")).thenReturn(deviceStates);
        when(installations.get("owner", "inst-1")).thenReturn(installed(true, "installed"));
    }

    @Test
    void installFreezesRevisionAndReportsReadyDevice() {
        stubCreate(List.of(new AppInstallationStore.DeviceState("device-1", "local", "pending", null)));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) service.execute("app_install",
                Map.of("appId", "app-1", "roleBindings", Map.of("local", "device-1")));

        assertEquals("inst-1", result.get("installationId"));
        assertEquals(true, result.get("ok"));
        assertEquals(false, result.get("terminalRulesInstalled"));
    }

    @Test
    void installRejectsUnownedDevice() {
        when(devices.ownsDevice("device-1")).thenReturn(false);
        stubCreate(List.of(new AppInstallationStore.DeviceState("device-1", "local", "failed", "设备不存在或不属于当前账号")));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) service.execute("app_install",
                Map.of("appId", "app-1", "roleBindings", Map.of("local", "device-1")));

        assertTrue(((List<?>) result.get("devices")).get(0).toString().contains("failed"));
    }

    @Test
    void installRejectsIncompleteRoleBindings() {
        OperationFailure failure = assertThrows(OperationFailure.class, () -> service.execute("app_install",
                Map.of("appId", "app-1", "roleBindings", Map.of())));
        assertEquals("invalid_bindings", failure.code);
    }

    @Test
    void installRejectsUnsupportedPageTemplate() {
        when(capabilities.schemaOf("device-1")).thenReturn(Optional.of(schema("text_section")));
        stubCreate(List.of(new AppInstallationStore.DeviceState("device-1", "local", "failed", "设备未声明支持页面模板 menu_section")));

        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) service.execute("app_install",
                Map.of("appId", "app-1", "roleBindings", Map.of("local", "device-1")));

        assertTrue(((List<?>) result.get("devices")).get(0).toString().contains("menu_section"));
    }

    @Test
    void controlToggleAndUninstall() {
        when(installations.get("owner", "inst-1")).thenReturn(installed(true, "installed"));
        when(installations.setEnabled("owner", "inst-1", false)).thenReturn(installed(false, "installed"));
        when(installations.uninstall("owner", "inst-1")).thenReturn(installed(false, "uninstalled"));

        @SuppressWarnings("unchecked")
        Map<String, Object> disabled = (Map<String, Object>) service.execute("app_control", Map.of("installationId", "inst-1", "action", "disable"));
        assertEquals(false, disabled.get("enabled"));

        @SuppressWarnings("unchecked")
        Map<String, Object> uninstalled = (Map<String, Object>) service.execute("app_control", Map.of("installationId", "inst-1", "action", "uninstall"));
        assertEquals("uninstalled", uninstalled.get("status"));
    }

    @Test
    void openUsesUnifiedTerminalEntry() {
        when(installations.get("owner", "inst-1")).thenReturn(installed(true, "installed"));
        when(terminal.open(any())).thenReturn(Map.of("ok", true, "runId", "run-open"));
        Object result = service.execute("app_control", Map.of("installationId", "inst-1", "action", "open"));
        assertEquals(Map.of("ok", true, "runId", "run-open"), result);
        verify(terminal).open(any());
    }
}
