package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.common.exception.CommonException;
import com.zwbd.agentnexus.sdui.device.contract.DeviceRuntimeViewPort;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import com.zwbd.agentnexus.sdui.device.model.DeviceInventoryView;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeviceInventoryQueryServiceTest {

    @Test
    void normalizesReportedPageAndSizeToAppliedBounds() {
        OwnedDeviceQuery devices = mock(OwnedDeviceQuery.class);
        DeviceTelemetryQueryService telemetry = mock(DeviceTelemetryQueryService.class);
        DeviceRuntimeViewPort runtimeViews = mock(DeviceRuntimeViewPort.class);
        when(devices.listOwned()).thenReturn(List.of());

        DeviceInventoryQueryService query = new DeviceInventoryQueryService(devices, telemetry, runtimeViews);
        DeviceInventoryView response = query.query(null, null, null, null,
                "lastSeenAt", "desc", -3, 5000);

        assertEquals(0, response.page());
        assertEquals(200, response.size());
        assertEquals(0, response.totalCount());
    }

    @Test
    void rejectsUnknownSortFieldOrDirectionBeforeReadingDevices() {
        OwnedDeviceQuery devices = mock(OwnedDeviceQuery.class);
        DeviceTelemetryQueryService telemetry = mock(DeviceTelemetryQueryService.class);
        DeviceRuntimeViewPort runtimeViews = mock(DeviceRuntimeViewPort.class);
        DeviceInventoryQueryService query = new DeviceInventoryQueryService(devices, telemetry, runtimeViews);

        assertThrows(CommonException.class,
                () -> query.query(null, null, null, null, "board", "desc", 0, 20));
        assertThrows(CommonException.class,
                () -> query.query(null, null, null, null, "name", "newest", 0, 20));

        verifyNoInteractions(devices, telemetry, runtimeViews);
    }

    @Test
    void statusFilterUsesLiveConnectionStateInsteadOfPossiblyStaleDatabaseStatus() {
        OwnedDeviceQuery devices = mock(OwnedDeviceQuery.class);
        DeviceTelemetryQueryService telemetry = mock(DeviceTelemetryQueryService.class);
        DeviceRuntimeViewPort runtimeViews = mock(DeviceRuntimeViewPort.class);
        when(devices.listOwned()).thenReturn(List.of(
                profile("live-online", "OFFLINE"), profile("live-offline", "ONLINE")));
        when(runtimeViews.viewOf("live-online")).thenReturn(runtime(true));
        when(runtimeViews.viewOf("live-offline")).thenReturn(runtime(false));
        when(telemetry.latestForOwnedDevices(List.of("live-online"))).thenReturn(Map.of());

        DeviceInventoryView result = new DeviceInventoryQueryService(devices, telemetry, runtimeViews)
                .query("ONLINE", null, null, null, "name", "asc", 0, 20);

        assertEquals(1, result.totalCount());
        assertEquals("live-online", result.items().get(0).deviceId());
        assertEquals("ONLINE", result.items().get(0).status());
        assertTrue(result.items().stream().noneMatch(item -> item.deviceId().equals("live-offline")));
        verify(telemetry).latestForOwnedDevices(List.of("live-online"));
    }

    @Test
    void unclaimedInventoryDiscoversDevicesOutsideCurrentOwnerScope() {
        OwnedDeviceQuery devices = mock(OwnedDeviceQuery.class);
        DeviceTelemetryQueryService telemetry = mock(DeviceTelemetryQueryService.class);
        DeviceRuntimeViewPort runtimeViews = mock(DeviceRuntimeViewPort.class);
        DeviceProfile device = new DeviceProfile("1051DB3980E4", "LCD085", "OFFLINE",
                "UNCLAIMED", null, null, null, 1, 0L, null, null, null);
        when(devices.listUnclaimed()).thenReturn(List.of(device));
        when(runtimeViews.viewOf(device.deviceId())).thenReturn(runtime(true));

        var result = new DeviceInventoryQueryService(devices, telemetry, runtimeViews)
                .query(null, "UNCLAIMED", null, null, "name", "asc", 0, 12);

        assertEquals(1, result.totalCount());
        assertEquals(device.deviceId(), result.items().get(0).deviceId());
        assertEquals("ONLINE", result.items().get(0).status());
        org.mockito.Mockito.verify(devices, org.mockito.Mockito.never()).listOwned();
        verifyNoInteractions(telemetry);
    }

    private static DeviceProfile profile(String id, String storedStatus) {
        return new DeviceProfile(id, id, storedStatus, "CLAIMED", null, null, null, 1,
                0L, null, null, null);
    }

    private static DeviceRuntimeViewPort.RuntimeView runtime(boolean online) {
        return new DeviceRuntimeViewPort.RuntimeView(online, java.util.Optional.empty(), "ready",
                null, null, null, false, null, null);
    }
}
