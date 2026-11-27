package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.orchestration.deploy.*;
import com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService;
import com.zwbd.agentnexus.sdui.orchestration.run.BusinessRunQueryService;
import com.zwbd.agentnexus.sdui.orchestration.trigger.DeploymentFreezeService;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncService;
import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AgentDeploymentServiceTest {
    private final AgentDeviceService devices = mock(AgentDeviceService.class);
    private final DeviceResourceService resources = mock(DeviceResourceService.class);
    private final ResourceSyncService sync = mock(ResourceSyncService.class);
    private final SdInventoryReconciler inventory = mock(SdInventoryReconciler.class);
    private final DeploymentFreezeService freeze = mock(DeploymentFreezeService.class);
    private final BusinessMaterialService materials = mock(BusinessMaterialService.class);
    private final DeploymentManagementService deployments = mock(DeploymentManagementService.class);
    private final AgentDeploymentRequestService requests = mock(AgentDeploymentRequestService.class);
    private final BusinessRunQueryService runs = mock(BusinessRunQueryService.class);
    private final BusinessUsageQueryService usage = mock(BusinessUsageQueryService.class);
    private final com.zwbd.agentnexus.sdui.orchestration.trigger.ExternalTriggerService externalTriggers =
            mock(com.zwbd.agentnexus.sdui.orchestration.trigger.ExternalTriggerService.class);
    private final AgentDeploymentService service = new AgentDeploymentService(devices, resources, sync, inventory,
            freeze, materials, deployments, requests, runs, usage, externalTriggers, mock(com.zwbd.agentnexus.sdui.workflow.WorkflowV2AgentService.class));

    private Map<String, Object> deployArgs() {
        return Map.of("businessId", "biz", "expectedRevision", 2, "localDeviceId", "A", "requestId", "req");
    }

    private void ownedAndKnown() {
        when(devices.ownsDevice("A")).thenReturn(true);
        when(deployments.status("dep")).thenReturn(Optional.of(new DeploymentManagementService.DeploymentStatusProjection(
                "dep", "biz", "Demo", 1, "active", new DeviceBindings("A", List.of()), Map.of(), List.of("A"), null, null)));
    }

    @Test
    void replayReturnsTheOriginalDeploymentWithoutReinstalling() {
        ownedAndKnown();
        when(requests.freezeOnce(eq("req"), eq("biz"), eq(2), any())).thenReturn(new AgentDeploymentRequestService.Request("req", "dep", true));
        var result = (AgentDeploymentService.DeploymentResult) service.execute("deploy_business", deployArgs());
        assertThat(result.replayed()).isTrue();
        assertThat(result.deploymentId()).isEqualTo("dep");
        verify(deployments, never()).install(anyString());
    }

    @Test
    void installationFailureKeepsAnAddressableDeployment() {
        ownedAndKnown();
        when(requests.freezeOnce(eq("req"), eq("biz"), eq(2), any())).thenReturn(new AgentDeploymentRequestService.Request("req", "dep", false));
        when(deployments.install("dep")).thenThrow(new IllegalStateException("connection changed"));
        assertThatThrownBy(() -> service.execute("deploy_business", deployArgs()))
                .isInstanceOfSatisfying(AgentDeploymentService.OperationFailure.class, error -> {
                    assertThat(error.code).isEqualTo("installation_result_unknown");
                    assertThat(error.detail).isEqualTo(Map.of("requestId", "req", "deploymentId", "dep"));
                });
    }

    @Test
    void partialInstallationIsReturnedWithoutClaimingAllDevicesSucceeded() {
        ownedAndKnown();
        when(requests.freezeOnce(eq("req"), eq("biz"), eq(2), any())).thenReturn(new AgentDeploymentRequestService.Request("req", "dep", false));
        when(deployments.install("dep")).thenReturn(new DeploymentManagementService.InstallProjection("dep", 2, 0, 1, 1,
                List.of(new DeploymentManagementService.DeviceInstallProjection("A", "local", "failed", "busy"))));
        var result = (AgentDeploymentService.DeploymentResult) service.execute("deploy_business", deployArgs());
        assertThat(result.installation().failed()).isEqualTo(1);
        verify(requests).freezeOnce(eq("req"), eq("biz"), eq(2), any());
    }

    @Test
    void ownershipIsCheckedBeforeCreatingTasksOrDeployments() {
        assertThatThrownBy(() -> service.execute("sync_material", Map.of("deviceId", "other", "resourceId", "r")))
                .isInstanceOf(BusinessAuthoringService.Missing.class);
        assertThatThrownBy(() -> service.execute("deploy_business", deployArgs()))
                .isInstanceOf(BusinessAuthoringService.Missing.class);
        verifyNoInteractions(sync, requests);
    }

    @Test
    void refreshFailureIsExplicitAndCannotBeMistakenForEmptyInventory() {
        when(devices.ownsDevice("A")).thenReturn(true);
        when(inventory.reconcile("A")).thenReturn(CompletableFuture.failedFuture(new IllegalStateException("offline")));
        assertThatThrownBy(() -> service.execute("refresh_device_resources", Map.of("deviceId", "A")))
                .isInstanceOfSatisfying(AgentDeploymentService.OperationFailure.class,
                        error -> assertThat(error.code).isEqualTo("inventory_refresh_failed"));
    }

    @Test
    void unknownDeploymentCannotReadRunsOrReinstall() {
        assertThatThrownBy(() -> service.execute("get_deployment_runs", Map.of("deploymentId", "other")))
                .isInstanceOf(BusinessAuthoringService.Missing.class);
        assertThatThrownBy(() -> service.execute("retry_deployment_install", Map.of("deploymentId", "other")))
                .isInstanceOf(BusinessAuthoringService.Missing.class);
        verifyNoInteractions(runs);
        verify(deployments, never()).install(anyString());
    }

    @Test
    void repeatedOrOverlappingBindingsAndMissingRequestIdAreRejected() {
        when(devices.ownsDevice(anyString())).thenReturn(true);
        var args = new java.util.LinkedHashMap<>(deployArgs());
        args.put("targetDeviceIds", List.of("A"));
        assertThatThrownBy(() -> service.execute("deploy_business", args)).isInstanceOf(IllegalArgumentException.class);
        args.put("targetDeviceIds", List.of("B", "B"));
        assertThatThrownBy(() -> service.execute("deploy_business", args)).isInstanceOf(IllegalArgumentException.class);
        args.remove("requestId");
        assertThatThrownBy(() -> service.execute("deploy_business", args)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(requests);
    }
    @Test
    void inspectionListsEveryConsumerAndDoesNotStartSyncOrCreateADeployment() {
        when(devices.ownsDevice(anyString())).thenReturn(true);
        when(resources.snapshot(anyString())).thenAnswer(call -> new DeviceResourceService.DeviceResourcesView(
                call.getArgument(0), true, true, "ready", 1000L, 500L, Map.of(), 1L, null, true, null, true, null, 1, List.of()));
        var binding = new DeviceBindings("A", List.of("B"));
        when(freeze.prepare("biz", "A", List.of("B"), 2)).thenReturn(new DeploymentFreezeService.Preparation(
                null, 2, binding, Map.of(), null, null));
        var input = new com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Catalog("music", null, Map.of("sha256", "hash"));
        when(materials.dependencies(anyMap(), eq(binding))).thenReturn(List.of(
                new BusinessMaterialService.Dependency("A", "play", 0, "source", input),
                new BusinessMaterialService.Dependency("B", "play", 0, "source", input)));
        doThrow(new IllegalArgumentException("清单尚未确认")).when(materials).assertReady("B", input);
        var result = (AgentDeploymentService.Preparation) service.execute("inspect_business_deployment", Map.of(
                "businessId", "biz", "expectedRevision", 2, "localDeviceId", "A", "targetDeviceIds", List.of("B")));
        assertThat(result.ready()).isFalse();
        assertThat(result.advisoryOnly()).isTrue();
        assertThat(result.dependencies()).extracting(AgentDeploymentService.Dependency::deviceId).containsExactly("A", "B");
        assertThat(result.dependencies().get(0).ready()).isTrue();
        assertThat(result.dependencies().get(1).reason()).contains("清单尚未确认");
        verifyNoInteractions(sync, requests);
        verify(freeze, never()).freeze(anyString(), anyString(), anyList(), anyInt());
    }

    @Test
    void triggerPreservesValuesAndIdempotencyKeyAndExposesRejection() {
        var values = Map.<String, Object>of("text", "hello");
        when(externalTriggers.accept("biz", "announce", "secret", "stable-key", values))
                .thenReturn(new com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerOutcome.Rejected(
                        "invalid_values", 400, "invalid input", List.of("text")));
        assertThatThrownBy(() -> service.execute("trigger_business", Map.of(
                "businessId", "biz", "triggerName", "announce", "credential", "secret",
                "idempotencyKey", "stable-key", "values", values)))
                .isInstanceOfSatisfying(AgentDeploymentService.OperationFailure.class,
                        error -> assertThat(error.code).isEqualTo("invalid_values"));
        verify(externalTriggers).accept("biz", "announce", "secret", "stable-key", values);
    }

    @Test
    void unknownDeploymentCannotBeUninstalledOrDeleted() {
        assertThatThrownBy(() -> service.execute("uninstall_deployment", Map.of("deploymentId", "other")))
                .isInstanceOf(BusinessAuthoringService.Missing.class);
        assertThatThrownBy(() -> service.execute("delete_deployment", Map.of("deploymentId", "other")))
                .isInstanceOf(BusinessAuthoringService.Missing.class);
        verify(deployments, never()).uninstall(anyString());
        verify(deployments, never()).delete(anyString());
    }

}
