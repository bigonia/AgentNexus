package com.zwbd.agentnexus.sdui.device.persistence;

import java.time.Instant;

/** Named projection matching the native telemetry bucket aggregation columns. */
public interface TelemetryBucketProjection {
    Instant getBucket();
    Number getAvgRssi();
    Number getMinRssi();
    Number getMaxRssi();
    Number getAvgTemp();
    Number getMinTemp();
    Number getMaxTemp();
    Number getAvgHeapInt();
    Number getMinHeapInt();
    Number getMaxHeapInt();
    Number getAvgHeapTotal();
    Number getAvgHeapDma();
    Number getAvgFragInt();
    Number getMinFragInt();
    Number getMaxFragInt();
    Number getAvgFragDma();
    Number getAvgBat();
    Number getMinBat();
    Number getMaxBat();
    Number getAvgBatMv();
}
