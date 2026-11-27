package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService;
import com.zwbd.agentnexus.sdui.orchestration.trigger.FreezeOutcome;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DeploymentControllerTest {

    @Test
    void deploymentRequestCreatesVersionAndImmediatelyInstallsIt() {
        DeploymentManagementService deployments = mock(DeploymentManagementService.class);
        FreezeOutcome.Frozen frozen = new FreezeOutcome.Frozen("dep", "biz", "device", List.of(),
                List.of(), null, null);
        var installation = new DeploymentManagementService.InstallProjection("dep", 1, 0, 1, 0,
                List.of(new DeploymentManagementService.DeviceInstallProjection("device", "local", "ok", null)));
        when(deployments.freeze("biz", "device", List.of(), 2)).thenReturn(frozen);
        when(deployments.install("dep")).thenReturn(installation);
        var controller = new DeploymentController(deployments,
                mock(com.zwbd.agentnexus.sdui.orchestration.run.BusinessRunQueryService.class));
        var response = controller.deploy("biz",
                new com.zwbd.agentnexus.sdui.orchestration.deploy.FreezeDeploymentRequest(2, "device", List.of()));
        assertThat(response.getData()).isEqualTo(new DeploymentManagementService.DeployProjection(frozen, installation));
        org.mockito.Mockito.verify(deployments).install("dep");
    }

    @Test
    void freezeRejectionKeepsMachineCodeAndDetailsAsStructuredData() {
        DeploymentManagementService deployments = mock(DeploymentManagementService.class);
        FreezeOutcome.Rejected rejected = new FreezeOutcome.Rejected(
                FreezeOutcome.Codes.DEVICE_ROLES_MUST_BE_DISTINCT,
                "本机不能同时作为对端设备", List.of("device-1"));
        when(deployments.freeze("biz", "device-1", List.of("device-1"), 2)).thenReturn(rejected);

        var response = new DeploymentController(deployments, mock(com.zwbd.agentnexus.sdui.orchestration.run.BusinessRunQueryService.class)).deploy("biz",
                new com.zwbd.agentnexus.sdui.orchestration.deploy.FreezeDeploymentRequest(
                        2, "device-1", List.of("device-1")));

        assertThat(response.getCode()).isEqualTo(40000);
        assertThat(response.getMessage()).isEqualTo("本机不能同时作为对端设备");
        assertThat(response.getData()).isEqualTo(rejected);
    }

    @Test
    void uninstallReturnsPerDevicePartialOutcomeProjection() {
        DeploymentManagementService deployments = mock(DeploymentManagementService.class);
        when(deployments.uninstall("dep-1")).thenReturn(
                new DeploymentManagementService.UninstallProjection("dep-1", 1, 1, 0, List.of(
                        new DeploymentManagementService.DeviceInstallProjection(
                                "device-1", "local", "uninstalled", null),
                        new DeploymentManagementService.DeviceInstallProjection(
                                "device-2", "target", "skipped", "device_offline"))));

        var response = new DeploymentController(deployments, mock(com.zwbd.agentnexus.sdui.orchestration.run.BusinessRunQueryService.class)).uninstall("dep-1");

        assertThat(response.getCode()).isEqualTo(20000);
        assertThat(response.getData().succeeded()).isEqualTo(1);
        assertThat(response.getData().offline()).isEqualTo(1);
        assertThat(response.getData().devices()).hasSize(2);
    }
}
