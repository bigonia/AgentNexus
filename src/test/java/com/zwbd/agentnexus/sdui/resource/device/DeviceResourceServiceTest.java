package com.zwbd.agentnexus.sdui.resource.device;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.resource.catalog.persistence.SduiResourceRepository;
import com.zwbd.agentnexus.sdui.resource.device.persistence.SduiDeviceStorageEntity;
import com.zwbd.agentnexus.sdui.resource.device.persistence.SduiDeviceStorageRepository;
import com.zwbd.agentnexus.sdui.resource.sync.persistence.ResourceSyncJobRepository;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class DeviceResourceServiceTest {
    @Test
    void changedInventoryInvalidatesPreviousAvailabilityBeforeTheNextFullScan() {
        var repository = mock(SduiDeviceStorageRepository.class);
        var stored = new SduiDeviceStorageEntity();
        stored.setDeviceId("device"); stored.setConnectionGeneration(1); stored.setInventoryGeneration(10L);
        stored.setValid(true); stored.setState("ready");
        when(repository.findFirstByDeviceId("device")).thenReturn(Optional.of(stored));
        var owned = mock(OwnedDeviceQuery.class);
        when(owned.findOwned("device")).thenReturn(Optional.of(mock(com.zwbd.agentnexus.sdui.device.model.DeviceProfile.class)));
        var service = new DeviceResourceService(owned, mock(SduiResourceRepository.class),
                repository, mock(ResourceSyncJobRepository.class), mock(DeviceConnectionRegistry.class), mock(DeviceTenantScope.class));
        service.recordStorageStatus("device", 1, new DeviceResourceService.StorageObservation("ready", true,
                Map.of(), 10000, 5000, 11, null, true, List.of()));
        assertThat(stored.isValid()).isFalse();
        assertThat(stored.getLastError()).isEqualTo("inventory_changed");
        verify(repository).save(stored);
    }
}
