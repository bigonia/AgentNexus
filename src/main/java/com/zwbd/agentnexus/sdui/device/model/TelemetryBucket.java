package com.zwbd.agentnexus.sdui.device.model;

import java.time.LocalDateTime;

/** Device telemetry aggregate for one time bucket. */
public record TelemetryBucket(LocalDateTime bucket, Number avgRssi, Number minRssi, Number maxRssi,
                              Number avgTemp, Number minTemp, Number maxTemp,
                              Number avgHeapInt, Number minHeapInt, Number maxHeapInt,
                              Number avgHeapTotal, Number avgHeapDma,
                              Number avgFragInt, Number minFragInt, Number maxFragInt,
                              Number avgFragDma, Number avgBat, Number minBat, Number maxBat,
                              Number avgBatMv) { }
