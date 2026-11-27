package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.sdui.device.contract.DeviceRuntimeViewPort;
import com.zwbd.agentnexus.sdui.device.contract.DeviceConnectionHistoryStore;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeviceConnectionHistoryQueryServiceTest {

    @Test
    void doesNotReadRuntimeOrHistoryForDeviceOutsideCurrentTenant() {
        OwnedDeviceQuery devices = mock(OwnedDeviceQuery.class);
        DeviceConnectionHistoryStore history = mock(DeviceConnectionHistoryStore.class);
        DeviceRuntimeViewPort runtime = mock(DeviceRuntimeViewPort.class);
        when(devices.findOwned("device-bob")).thenReturn(Optional.empty());
        DeviceConnectionHistoryQueryService query = new DeviceConnectionHistoryQueryService(devices, history, runtime);

        assertTrue(query.query("device-bob", 0, 20).isEmpty());

        verify(history, never()).fetch("device-bob", 0, 20);
        verify(runtime, never()).viewOf("device-bob");
    }
}
