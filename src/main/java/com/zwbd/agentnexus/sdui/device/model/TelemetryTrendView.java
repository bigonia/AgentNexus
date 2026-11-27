package com.zwbd.agentnexus.sdui.device.model;

import java.util.List;
import java.util.Map;

/** Application result for telemetry chart aggregation. */
public record TelemetryTrendView(String deviceId, String range, String bucket, int pointCount,
                                 Map<String, Map<String, List<Point>>> series) {
    public record Point(String ts, Number avg, Number min, Number max) { }
}
