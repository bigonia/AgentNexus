package com.zwbd.agentnexus.sdui.device.contract;

import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryPage;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryView;
import com.zwbd.agentnexus.sdui.device.model.TelemetryBucket;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Persistence boundary for telemetry samples, aggregates, and retention. */
public interface DeviceTelemetryStore {
    DeviceTelemetryPage page(String deviceId, int page, int size);
    Optional<DeviceTelemetryView> latest(String deviceId);
    Map<String, DeviceTelemetryView> latestForDevices(Collection<String> deviceIds);
    List<TelemetryBucket> aggregate(String deviceId, LocalDateTime start, LocalDateTime end, int bucketSeconds);
    void deleteForDevice(String deviceId);
    long deleteBefore(LocalDateTime cutoff);
}
