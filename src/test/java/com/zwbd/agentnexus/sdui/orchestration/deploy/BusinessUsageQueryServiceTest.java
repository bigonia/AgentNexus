package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerEntry;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class BusinessUsageQueryServiceTest {
    private final BusinessDeploymentStore deployments = mock(BusinessDeploymentStore.class);
    private final DeploymentRuntimePort runtime = mock(DeploymentRuntimePort.class);
    private final BusinessUsageQueryService usage = new BusinessUsageQueryService(deployments, runtime);

    @Test
    void exportsRequestedFrozenDeploymentWithoutAnInstalledDeviceOrApplicationLookup() {
        when(deployments.find("dep-1")).thenReturn(Optional.of(snapshot("active", true, true)));

        var result = usage.exportDeployment("dep-1").orElseThrow();

        assertThat(result.name()).isEqualTo("Frozen dashboard");
        assertThat(result.instances()).hasSize(1);
        var instance = result.instances().get(0);
        assertThat(instance.deviceId()).isEqualTo("device-1");
        assertThat(instance.credential()).isEmpty();
        assertThat(instance.triggers()).extracting(BusinessUsageQueryService.TriggerProjection::name)
                .containsExactly("generate");
        verify(deployments).find("dep-1");
        verifyNoMoreInteractions(deployments);
    }

    @Test
    void mcpApplicationExportUsesInstalledFrozenTriggersWithoutTheEditorSnapshot() {
        var frozen = snapshot("active", false, true);
        var installed = new DeploymentSnapshot(frozen.id(), frozen.businessId(), frozen.status(),
                frozen.slotBindings(), frozen.businessSnapshot(), frozen.frozenPlans(),
                Map.of("device-1", new DeviceStatus(DeviceDeploymentState.OK, null, Map.of("applied", true))),
                frozen.deployedAt(), null);
        when(deployments.active()).thenReturn(List.of(installed));
        var result = usage.export("biz-1").orElseThrow();
        assertThat(result.instances().get(0).triggers())
                .extracting(BusinessUsageQueryService.TriggerProjection::name).containsExactly("generate");
    }

    @Test
    void missingDeploymentReturnsEmpty() {
        when(deployments.find("missing")).thenReturn(Optional.empty());
        assertThat(usage.exportDeployment("missing")).isEmpty();
    }

    @Test
    void stoppedDeploymentCannotBeExported() {
        when(deployments.find("dep-1")).thenReturn(Optional.of(snapshot("stopped", true, true)));
        assertThatThrownBy(() -> usage.exportDeployment("dep-1"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("已停止");
    }

    @Test
    void exportsFrozenTriggersEvenWhenTheFullBusinessSnapshotIsMissing() {
        when(deployments.find("dep-1")).thenReturn(Optional.of(snapshot("active", false, true)));
        var result = usage.exportDeployment("dep-1").orElseThrow();
        assertThat(result.instances().get(0).triggers())
                .extracting(BusinessUsageQueryService.TriggerProjection::name).containsExactly("generate");
    }

    @Test
    void deploymentWithoutExternalTriggersReportsTheReasonBeforeCredentialRotation() {
        when(deployments.find("dep-1")).thenReturn(Optional.of(snapshot("active", true, false)));
        assertThatThrownBy(() -> usage.exportDeployment("dep-1"))
                .isInstanceOf(IllegalStateException.class).hasMessage("此部署没有外部触发器");
    }

    private DeploymentSnapshot snapshot(String state, boolean includeDefinition, boolean external) {
        var definition = new BusinessDefinition("biz-1", "Frozen dashboard", "description", null,
                List.of(), List.of(), false);
        var catalog = TriggerCatalog.ofFrozen("biz-1", external
                ? List.of(TriggerEntry.external("render", "generate", Map.of())) : List.of(), null);
        var plan = new FrozenScenePlan(catalog, List.of(), List.of(), List.of());
        return new DeploymentSnapshot("dep-1", "biz-1", state, new DeviceBindings("device-1", List.of()),
                includeDefinition ? BusinessDefinitionCodec.toMap(definition) : Map.of(),
                Map.of("device-1", plan), Map.of(), LocalDateTime.now(), null);
    }
}
