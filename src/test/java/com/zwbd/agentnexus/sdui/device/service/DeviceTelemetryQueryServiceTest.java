package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTelemetryStore;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryView;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeviceTelemetryQueryServiceTest {

    private OwnedDeviceQuery devices;
    private DeviceTelemetryStore telemetry;
    private DeviceTelemetryQueryService service;

    @BeforeEach
    void setUp() {
        devices = mock(OwnedDeviceQuery.class);
        telemetry = mock(DeviceTelemetryStore.class);
        service = new DeviceTelemetryQueryService(devices, telemetry);
    }

    @Test
    void latestTelemetryIsReturnedOnlyAfterOwnershipCheck() {
        DeviceTelemetryView latest = sample("device-alice", -42);
        when(devices.findOwned("device-alice")).thenReturn(Optional.of(ownedDevice("device-alice")));
        when(telemetry.latest("device-alice")).thenReturn(Optional.of(latest));

        assertEquals(-42, service.latest("device-alice").wifiRssi());
        verify(telemetry).latest("device-alice");
    }

    @Test
    void foreignDeviceIsRejectedBeforeTelemetryStoreAccess() {
        when(devices.findOwned("device-bob")).thenReturn(Optional.empty());

        assertThrows(IllegalArgumentException.class, () -> service.latest("device-bob"));

        verify(telemetry, never()).latest("device-bob");
    }

    @Test
    void latestBatchIsRestrictedToDevicesOwnedByCurrentTenant() {
        DeviceProfile owned = ownedDevice("device-alice");
        when(devices.listOwned()).thenReturn(List.of(owned));
        when(telemetry.latestForDevices(List.of("device-alice")))
                .thenReturn(Map.of("device-alice", sample("device-alice", -41)));

        var result = service.latestForOwnedDevices(List.of("device-alice", "device-bob"));

        assertEquals(-41, result.get("device-alice").wifiRssi());
        assertEquals(1, result.size());
        verify(telemetry).latestForDevices(List.of("device-alice"));
    }

    private static DeviceTelemetryView sample(String deviceId, int wifiRssi) {
        return new DeviceTelemetryView(7L, deviceId, wifiRssi, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null);
    }

    private static DeviceProfile ownedDevice(String deviceId) {
        return new DeviceProfile(deviceId, "device", "ONLINE", "CLAIMED", null,
                null, null, 1, 0L, null, null, null);
    }
}
