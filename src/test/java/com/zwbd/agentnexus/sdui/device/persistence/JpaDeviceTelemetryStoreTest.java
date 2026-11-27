package com.zwbd.agentnexus.sdui.device.persistence;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JpaDeviceTelemetryStoreTest {

    @Test
    void mapsLatestPersistenceEntityToApplicationProjection() {
        SduiDeviceTelemetryRepository repository = mock(SduiDeviceTelemetryRepository.class);
        SduiDeviceTelemetry entity = new SduiDeviceTelemetry();
        entity.setId(9L);
        entity.setDeviceId("dev-1");
        entity.setWifiRssi(-47);
        entity.setUserId("tenant-secret");
        when(repository.findFirstByDeviceIdOrderByCreatedAtDesc("dev-1")).thenReturn(entity);
        JpaDeviceTelemetryStore store = new JpaDeviceTelemetryStore(repository);

        var view = store.latest("dev-1").orElseThrow();

        assertEquals(9L, view.id());
        assertEquals(-47, view.wifiRssi());
    }

    @Test
    void mapsSqlAggregateProjectionToDeviceTelemetryBucket() {
        SduiDeviceTelemetryRepository repository = mock(SduiDeviceTelemetryRepository.class);
        TelemetryBucketProjection row = mock(TelemetryBucketProjection.class);
        LocalDateTime bucketTime = LocalDateTime.parse("2026-09-25T12:00:00");
        when(row.getBucket()).thenReturn(bucketTime.atZone(ZoneId.systemDefault()).toInstant());
        when(row.getAvgRssi()).thenReturn(-40.5);
        when(row.getAvgTemp()).thenReturn(22.25);
        when(repository.aggregateByBucket("dev-1", bucketTime.minusHours(1), bucketTime, 60))
                .thenReturn(List.of(row));
        JpaDeviceTelemetryStore store = new JpaDeviceTelemetryStore(repository);

        var mapped = store.aggregate("dev-1", bucketTime.minusHours(1), bucketTime, 60).get(0);

        assertEquals(bucketTime, mapped.bucket());
        assertEquals(-40.5, mapped.avgRssi());
        assertEquals(22.25, mapped.avgTemp());
    }
}
