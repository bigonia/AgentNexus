package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class DeviceDeploymentRecoveryServiceTest {
    @Test
    void restoresBoundDeploymentEvenWhenThereIsNoAppliedSnapshotYet() {
        var store = mock(BusinessDeploymentStore.class);
        var installer = mock(DeploymentService.class);
        var deployment = mock(DeploymentSnapshot.class);
        when(deployment.id()).thenReturn("dep-1");
        when(store.recoverableOfDevice("device-1")).thenReturn(java.util.List.of(deployment));
        when(installer.restoreDevice("dep-1", "device-1")).thenReturn(
                new DeploymentService.DeployResult("dep-1", java.util.Map.of(), 1, 0, 1, 0));
        assertThat(new DeviceDeploymentRecoveryService(store, installer).recover("device-1")).isTrue();
        verify(installer).restoreDevice("dep-1", "device-1");
    }

    @Test
    void leavesDefaultPageDecisionToBootstrapWhenNoActiveDeploymentExists() {
        var store = mock(BusinessDeploymentStore.class);
        var installer = mock(DeploymentService.class);
        when(store.recoverableOfDevice("device-1")).thenReturn(java.util.List.of());
        assertThat(new DeviceDeploymentRecoveryService(store, installer).recover("device-1")).isFalse();
        verifyNoInteractions(installer);
    }
}
