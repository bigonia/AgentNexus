package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.sdui.device.persistence.SduiDeviceTelemetry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface SduiDeviceTelemetryRepository extends JpaRepository<SduiDeviceTelemetry, Long> {
    Page<SduiDeviceTelemetry> findByDeviceIdOrderByCreatedAtDesc(String deviceId, Pageable pageable);


    List<SduiDeviceTelemetry> findByDeviceIdAndCreatedAtBetweenOrderByCreatedAtAsc(
            String deviceId, LocalDateTime start, LocalDateTime end);

    SduiDeviceTelemetry findFirstByDeviceIdOrderByCreatedAtDesc(String deviceId);

    @Query(value = """
            SELECT DISTINCT ON (device_id) *
            FROM sdui_device_telemetry
            WHERE device_id IN (:deviceIds)
            ORDER BY device_id, created_at DESC, id DESC
            """, nativeQuery = true)
    List<SduiDeviceTelemetry> findLatestByDeviceIds(@Param("deviceIds") List<String> deviceIds);

    void deleteByDeviceId(String deviceId);

    long deleteByCreatedAtBefore(LocalDateTime cutoff);

    /** Hourly bucket aggregation returning (bucket, count, avgWifiRssi, avgTemperature,
     *  avgFreeHeapInternal, avgFreeHeapTotal, avgFragInternalPct, avgBatteryPct). */
    @Query(value = """
        SELECT
            date_trunc('hour', created_at) AS bucket,
            COUNT(*) AS cnt,
            AVG(wifi_rssi) AS avg_rssi,
            AVG(temperature) AS avg_temp,
            AVG(free_heap_internal) AS avg_heap_int,
            AVG(free_heap_total) AS avg_heap_total,
            AVG(COALESCE(frag_internal_pct, 0)) AS avg_frag_int,
            AVG(COALESCE(frag_dma_pct, 0)) AS avg_frag_dma,
            AVG(COALESCE(battery_pct, 0)) AS avg_bat
        FROM sdui_device_telemetry
        WHERE device_id = :deviceId AND created_at BETWEEN :start AND :end
        GROUP BY bucket ORDER BY bucket ASC""", nativeQuery = true)
    List<Object[]> aggregateHourly(@Param("deviceId") String deviceId,
                                    @Param("start") LocalDateTime start,
                                    @Param("end") LocalDateTime end);

    /** Custom-bucket aggregation using epoch truncation.
     *  bucketSeconds: 60=1min, 300=5min, 600=10min, 3600=1h, 21600=6h */
    @Query(value = """
        SELECT
            to_timestamp(EXTRACT(EPOCH FROM created_at)::BIGINT / :bucketSec * :bucketSec) AS bucket,
            COUNT(*) AS cnt,
            AVG(wifi_rssi) AS "avgRssi",
            MIN(wifi_rssi) AS "minRssi",
            MAX(wifi_rssi) AS "maxRssi",
            AVG(temperature) AS "avgTemp",
            MIN(temperature) AS "minTemp",
            MAX(temperature) AS "maxTemp",
            AVG(free_heap_internal) AS "avgHeapInt",
            MIN(free_heap_internal) AS "minHeapInt",
            MAX(free_heap_internal) AS "maxHeapInt",
            AVG(free_heap_total) AS "avgHeapTotal",
            AVG(COALESCE(free_heap_dma, 0)) AS "avgHeapDma",
            AVG(COALESCE(frag_internal_pct, 0)) AS "avgFragInt",
            MIN(COALESCE(frag_internal_pct, 0)) AS "minFragInt",
            MAX(COALESCE(frag_internal_pct, 0)) AS "maxFragInt",
            AVG(COALESCE(frag_dma_pct, 0)) AS "avgFragDma",
            AVG(COALESCE(battery_pct, 0)) AS "avgBat",
            MIN(COALESCE(battery_pct, 0)) AS "minBat",
            MAX(COALESCE(battery_pct, 0)) AS "maxBat",
            AVG(COALESCE(battery_mv, 0)) AS "avgBatMv"
        FROM sdui_device_telemetry
        WHERE device_id = :deviceId AND created_at BETWEEN :start AND :end
        GROUP BY bucket ORDER BY bucket ASC""", nativeQuery = true)
    List<TelemetryBucketProjection> aggregateByBucket(@Param("deviceId") String deviceId,
                                                       @Param("start") LocalDateTime start,
                                                       @Param("end") LocalDateTime end,
                                                       @Param("bucketSec") int bucketSeconds);
}
