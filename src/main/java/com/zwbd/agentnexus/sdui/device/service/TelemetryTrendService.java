package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.common.exception.CommonException;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTelemetryStore;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.device.model.TelemetryBucket;
import com.zwbd.agentnexus.sdui.device.model.TelemetryTrendView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;

/**
 * Provides time-series aggregation of device telemetry for trend charts.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TelemetryTrendService {

    private final DeviceTelemetryStore telemetryRepository;
    private final OwnedDeviceQuery devices;

    /** bucketSeconds → bucket label */
    private static final Map<Integer, String> BUCKET_LABELS = Map.of(
            60, "1m", 300, "5m", 600, "10m", 3600, "1h", 21600, "6h"
    );

    /**
     * Determine auto bucket size based on time range.
     */
    public static int autoBucketSecondsForRange(String range) {
        return switch (range) {
            case "1h" -> 60;     // 1 minute
            case "6h" -> 300;    // 5 minutes
            case "24h" -> 600;   // 10 minutes
            case "7d" -> 3600;   // 1 hour
            case "30d" -> 21600; // 6 hours
            default -> throw new CommonException("unsupported telemetry range: " + range);
        };
    }

    /**
     * Parse range string to a start time.
     */
    public static LocalDateTime startForRange(String range) {
        return switch (range) {
            case "1h" -> LocalDateTime.now().minusHours(1);
            case "6h" -> LocalDateTime.now().minusHours(6);
            case "24h" -> LocalDateTime.now().minusHours(24);
            case "7d" -> LocalDateTime.now().minusDays(7);
            case "30d" -> LocalDateTime.now().minusDays(30);
            default -> throw new CommonException("unsupported telemetry range: " + range);
        };
    }

    /**
     * Build trend data for a device, returning per-metric series.
     *
     * @param deviceId     device ID
     * @param range        "1h" / "6h" / "24h" / "7d" / "30d"
     * @param bucketSec    bucket size in seconds, or 0 for auto
     * @param metricsParam "all" / "memory" / "temperature" / "wifi" / "battery"
     * @return structured trend data
     */
    private TelemetryTrendView buildTrends(String deviceId, String range, int bucketSec, String metricsParam) {
        devices.findOwned(deviceId)
                .orElseThrow(() -> new IllegalArgumentException("device not found or not owned"));
        if (bucketSec <= 0) {
            bucketSec = autoBucketSecondsForRange(range);
        }
        LocalDateTime start = startForRange(range);
        LocalDateTime end = LocalDateTime.now();

        List<TelemetryBucket> rows = telemetryRepository.aggregate(deviceId, start, end, bucketSec);

        boolean all = "all".equals(metricsParam);
        Map<String, Map<String, List<TelemetryTrendView.Point>>> series = new LinkedHashMap<>();

        if (all || "memory".equals(metricsParam)) {
            series.put("memory", buildMemorySeries(rows));
        }
        if (all || "temperature".equals(metricsParam)) {
            series.put("temperature", buildTemperatureSeries(rows));
        }
        if (all || "wifi".equals(metricsParam)) {
            series.put("wifi", buildWifiSeries(rows));
        }
        if (all || "battery".equals(metricsParam)) {
            series.put("battery", buildBatterySeries(rows));
        }

        return new TelemetryTrendView(deviceId, range,
                BUCKET_LABELS.getOrDefault(bucketSec, bucketSec + "s"), rows.size(), series);
    }

    /** Resolves HTTP-facing range/bucket choices at the telemetry application boundary. */
    public TelemetryTrendView buildTrends(String deviceId, String range, String bucket, String metricsParam) {
        String normalizedRange = normalize(range, "24h", Set.of("1h", "6h", "24h", "7d", "30d"), "range");
        String normalizedBucket = normalize(bucket, "auto", Set.of("auto", "1m", "5m", "10m", "1h", "6h"),
                "bucket");
        String normalizedMetrics = normalize(metricsParam, "all",
                Set.of("all", "memory", "temperature", "wifi", "battery"), "metrics");
        int bucketSeconds = switch (normalizedBucket) {
            case "1m" -> 60;
            case "5m" -> 300;
            case "10m" -> 600;
            case "1h" -> 3600;
            case "6h" -> 21600;
            default -> autoBucketSecondsForRange(normalizedRange);
        };
        return buildTrends(deviceId, normalizedRange, bucketSeconds, normalizedMetrics);
    }

    private static String normalize(String value, String defaultValue, Set<String> allowed, String parameter) {
        if (value == null) {
            return defaultValue;
        }
        String normalized = value.strip().toLowerCase(Locale.ROOT);
        if (!allowed.contains(normalized)) {
            throw new CommonException("unsupported telemetry " + parameter + ": " + value);
        }
        return normalized;
    }

    // ── Series builders ──
    private Map<String, List<TelemetryTrendView.Point>> buildMemorySeries(List<TelemetryBucket> rows) {
        Map<String, List<TelemetryTrendView.Point>> memory = new LinkedHashMap<>();
        memory.put("freeHeapTotal", toSeries(rows, TelemetryBucket::avgHeapTotal, null, null));
        memory.put("freeHeapInternal", toSeries(rows, TelemetryBucket::avgHeapInt,
                TelemetryBucket::minHeapInt, TelemetryBucket::maxHeapInt));
        memory.put("fragInternalPct", toSeries(rows, TelemetryBucket::avgFragInt,
                TelemetryBucket::minFragInt, TelemetryBucket::maxFragInt));
        memory.put("freeHeapDma", toSeries(rows, TelemetryBucket::avgHeapDma, null, null));
        memory.put("fragDmaPct", toSeries(rows, TelemetryBucket::avgFragDma, null, null));
        return memory;
    }

    private Map<String, List<TelemetryTrendView.Point>> buildTemperatureSeries(List<TelemetryBucket> rows) {
        Map<String, List<TelemetryTrendView.Point>> temp = new LinkedHashMap<>();
        temp.put("celsius", toSeries(rows, TelemetryBucket::avgTemp,
                TelemetryBucket::minTemp, TelemetryBucket::maxTemp));
        return temp;
    }

    private Map<String, List<TelemetryTrendView.Point>> buildWifiSeries(List<TelemetryBucket> rows) {
        Map<String, List<TelemetryTrendView.Point>> wifi = new LinkedHashMap<>();
        wifi.put("rssi", toSeries(rows, TelemetryBucket::avgRssi,
                TelemetryBucket::minRssi, TelemetryBucket::maxRssi));
        return wifi;
    }

    private Map<String, List<TelemetryTrendView.Point>> buildBatterySeries(List<TelemetryBucket> rows) {
        Map<String, List<TelemetryTrendView.Point>> battery = new LinkedHashMap<>();
        battery.put("batteryPct", toSeries(rows, TelemetryBucket::avgBat,
                TelemetryBucket::minBat, TelemetryBucket::maxBat));
        battery.put("batteryMv", toSeries(rows, TelemetryBucket::avgBatMv, null, null));
        return battery;
    }

    private List<TelemetryTrendView.Point> toSeries(List<TelemetryBucket> rows,
                                               Function<TelemetryBucket, Number> avg,
                                               Function<TelemetryBucket, Number> min,
                                               Function<TelemetryBucket, Number> max) {
        List<TelemetryTrendView.Point> points = new ArrayList<>();
        for (TelemetryBucket row : rows) {
            String timestamp = row.bucket() == null ? null : row.bucket().toString();
            points.add(new TelemetryTrendView.Point(timestamp, round(avg.apply(row)),
                    min == null ? null : round(min.apply(row)),
                    max == null ? null : round(max.apply(row))));
        }
        return points;
    }

    private static Number round(Number val) {
        if (val == null) return null;
        if (val instanceof BigDecimal bd) return bd.setScale(1, RoundingMode.HALF_UP).doubleValue();
        if (val instanceof Double d) return Math.round(d * 10.0) / 10.0;
        return val;
    }
}
