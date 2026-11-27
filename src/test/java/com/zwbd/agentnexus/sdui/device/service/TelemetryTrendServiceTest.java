package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.common.exception.CommonException;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTelemetryStore;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TelemetryTrendServiceTest {

    @Test
    void choosesStableAutomaticBucketSizesForSupportedRanges() {
        assertEquals(60, TelemetryTrendService.autoBucketSecondsForRange("1h"));
        assertEquals(300, TelemetryTrendService.autoBucketSecondsForRange("6h"));
        assertEquals(600, TelemetryTrendService.autoBucketSecondsForRange("24h"));
        assertEquals(3600, TelemetryTrendService.autoBucketSecondsForRange("7d"));
        assertEquals(21600, TelemetryTrendService.autoBucketSecondsForRange("30d"));
    }

    @Test
    void rejectsForeignDeviceBeforeReadingTrendSamples() {
        OwnedDeviceQuery devices = mock(OwnedDeviceQuery.class);
        DeviceTelemetryStore repository = mock(DeviceTelemetryStore.class);
        when(devices.findOwned("device-bob")).thenReturn(Optional.empty());
        TelemetryTrendService service = new TelemetryTrendService(repository, devices);

        assertThrows(IllegalArgumentException.class,
                () -> service.buildTrends("device-bob", "24h", "auto", "all"));

        verify(repository, never()).aggregate(
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void rejectsUnknownRangeBucketAndMetricInsteadOfReturningMisleadingEmptyTrends() {
        OwnedDeviceQuery devices = mock(OwnedDeviceQuery.class);
        DeviceTelemetryStore repository = mock(DeviceTelemetryStore.class);
        TelemetryTrendService service = new TelemetryTrendService(repository, devices);

        assertThrows(CommonException.class,
                () -> service.buildTrends("device-1", "forever", "auto", "all"));
        assertThrows(CommonException.class,
                () -> service.buildTrends("device-1", "24h", "quarterly", "all"));
        assertThrows(CommonException.class,
                () -> service.buildTrends("device-1", "24h", "auto", "voltage"));

        verifyNoInteractions(devices, repository);
    }
}
