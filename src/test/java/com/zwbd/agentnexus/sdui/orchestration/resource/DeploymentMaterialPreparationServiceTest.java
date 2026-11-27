package com.zwbd.agentnexus.sdui.orchestration.resource;

import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncJobService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncService;
import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class DeploymentMaterialPreparationServiceTest {
    private final BusinessMaterialService materials = mock(BusinessMaterialService.class);
    private final DeviceResourceService devices = mock(DeviceResourceService.class);
    private final ResourceSyncService sync = mock(ResourceSyncService.class);
    private final SdInventoryReconciler inventory = mock(SdInventoryReconciler.class);
    private final DeploymentMaterialPreparationService service =
            new DeploymentMaterialPreparationService(materials, devices, sync, inventory);
    private final DeviceBindings bindings = new DeviceBindings("A", List.of("B"));
    private final ValueArgument.Catalog input = new ValueArgument.Catalog("image", null, Map.of("sha256", "a".repeat(64)));

    private void dependency() {
        when(materials.dependencies(Map.of(), bindings)).thenReturn(List.of(
                new BusinessMaterialService.Dependency("A", "show", 0, "image", input),
                new BusinessMaterialService.Dependency("B", "show", 0, "image", input)));
    }

    @Test
    void readyContentDoesNotTransferAndOtherConsumersAreLeftForTheirInstall() {
        dependency();
        service.prepareForInstall(Map.of(), bindings, "A");
        verify(materials).assertReady("A", input);
        verify(materials, never()).assertReady("B", input);
        verifyNoInteractions(sync, inventory, devices);
    }

    @Test
    void missingContentIsAutomaticallyTransferredAndRechecked() {
        dependency();
        doThrow(new IllegalArgumentException("missing")).doThrow(new IllegalArgumentException("missing"))
                .doNothing().when(materials).assertReady("A", input);
        var snapshot = mock(DeviceResourceService.DeviceResourcesView.class);
        when(snapshot.snapshotValid()).thenReturn(true);
        when(devices.snapshot("A")).thenReturn(snapshot);
        var job = mock(ResourceSyncJobService.JobView.class);
        when(job.sha256()).thenReturn("a".repeat(64));
        when(job.state()).thenReturn("succeeded");
        when(sync.ensurePresent("A", "image")).thenReturn(job);
        service.prepareForInstall(Map.of(), bindings, "A");
        verify(sync).ensurePresent("A", "image");
        verify(materials, times(3)).assertReady("A", input);
    }

    @Test
    void catalogChangesCannotReplaceDeploymentContentDuringAutomaticTransfer() {
        dependency();
        doThrow(new IllegalArgumentException("missing")).when(materials).assertReady("A", input);
        var snapshot = mock(DeviceResourceService.DeviceResourcesView.class);
        when(snapshot.snapshotValid()).thenReturn(true);
        when(devices.snapshot("A")).thenReturn(snapshot);
        var job = mock(ResourceSyncJobService.JobView.class);
        when(job.sha256()).thenReturn("b".repeat(64));
        when(sync.ensurePresent("A", "image")).thenReturn(job);
        assertThrows(IllegalArgumentException.class, () -> service.prepareForInstall(Map.of(), bindings, "A"));
    }
}
