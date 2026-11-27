package com.zwbd.agentnexus.sdui.device.runtime;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService;
import com.zwbd.agentnexus.sdui.orchestration.contract.PrimaryViewSnapshotPort;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.display.DisplaySessionService;
import com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class TerminalRuntimeServiceTest {
    private final DeploymentManagementService deployments = mock(DeploymentManagementService.class);
    private final BusinessConfigService configs = mock(BusinessConfigService.class);
    private final CapabilityManagementQuery capabilities = mock(CapabilityManagementQuery.class);
    private final SectionViewResolver sections = mock(SectionViewResolver.class);
    private final DisplaySessionService displays = mock(DisplaySessionService.class);
    private final TerminalRuntimeService service = new TerminalRuntimeService(deployments, configs, capabilities, sections, displays);

    @BeforeEach
    void setUp() {
        when(deployments.deviceBusinessOrder("device")).thenReturn(
                new DeploymentManagementService.DeviceBusinessOrderProjection("device", "lighting", List.of("lighting", "dashboard"), Map.of()));
        business("lighting", "灯光控制");
        business("dashboard", "数据看板");
    }

    private void business(String id, String name) {
        var status = mock(DeploymentManagementService.DeploymentStatusProjection.class);
        when(status.businessId()).thenReturn(id + "-business");
        when(status.businessName()).thenReturn(name);
        when(status.deploymentSerial()).thenReturn(1L);
        when(deployments.status(id)).thenReturn(Optional.of(status));
    }

    @Test
    void keepsPrimaryOrderSeparateFromTheBusinessOwningTheView() {
        var config = BusinessConfig.empty("device", 0);
        when(configs.effectiveDeviceState("device")).thenReturn(Optional.of(
                new BusinessConfigService.EffectiveDeviceState(config, "lighting", 2, null, true)));
        when(sections.snapshot("device")).thenReturn(Optional.of(
                new PrimaryViewSnapshotPort.Snapshot(Map.of("sectionType", "menu"), "dashboard-home")));
        when(configs.stateForScene("device", "dashboard-home")).thenReturn(Optional.of(
                new BusinessConfigService.ActiveBusinessState(config, null, true, "dashboard")));
        when(capabilities.online("device")).thenReturn(true);

        var result = service.status("device");
        assertThat(result.businesses()).extracting(TerminalRuntimeService.Business::deploymentId)
                .containsExactly("lighting", "dashboard");
        assertThat(result.view().deploymentId()).isEqualTo("dashboard");
        assertThat(result.view().kind()).isEqualTo("section");
        assertThat(result.view().snapshotAvailable()).isTrue();
        assertThat(result.configuration().confirmation()).isEqualTo("confirmed");
        assertThat(result.online()).isTrue();
    }

    @Test
    void completedImageRemainsAViewWhenNoTransferSessionIsActive() {
        when(displays.modeOf("device")).thenReturn(DisplaySessionService.ViewMode.NONE);
        when(displays.imageSnapshot("device")).thenReturn(Optional.of(mock(DisplaySessionService.ImageSnapshot.class)));
        assertThat(service.status("device").view().kind()).isEqualTo("image");
        assertThat(service.status("device").view().snapshotAvailable()).isFalse();
    }

    @Test
    void distinguishesUnconfirmedMissingAndEmptyConfigurations() {
        assertThat(service.status("device").configuration().confirmation()).isEqualTo("unknown");
        when(configs.effectiveDeviceState("device")).thenReturn(Optional.of(
                new BusinessConfigService.EffectiveDeviceState(BusinessConfig.empty("device", 0), "lighting", 2, null, false)));
        assertThat(service.status("device").configuration().confirmation()).isEqualTo("unconfirmed");
        when(configs.effectiveDeviceState("device")).thenReturn(Optional.empty());
        when(deployments.deviceBusinessOrder("device")).thenReturn(
                new DeploymentManagementService.DeviceBusinessOrderProjection("device", null, List.of(), Map.of()));
        var result = service.status("device");
        assertThat(result.businesses()).isEmpty();
        assertThat(result.configuration().confirmation()).isEqualTo("none");
        assertThat(result.view().kind()).isEqualTo("none");
    }

    @Test
    void rejectedOrderDoesNotReturnAnApparentlySuccessfulStatus() {
        doThrow(new IllegalStateException("device_offline")).when(deployments)
                .setDeviceBusinessOrder("device", List.of("dashboard", "lighting"));
        assertThatThrownBy(() -> service.setBusinessOrder("device", List.of("dashboard", "lighting")))
                .hasMessage("device_offline");
        verify(deployments, never()).deviceBusinessOrder("device");
    }

    @Test
    void savingOrderReturnsTheNewUnifiedStatus() {
        var order = List.of("dashboard", "lighting");
        when(deployments.deviceBusinessOrder("device")).thenReturn(
                new DeploymentManagementService.DeviceBusinessOrderProjection("device", "dashboard", order, Map.of()));
        var result = service.setBusinessOrder("device", order);
        verify(deployments).setDeviceBusinessOrder("device", order);
        assertThat(result.businesses().get(0).businessName()).isEqualTo("数据看板");
    }
}
