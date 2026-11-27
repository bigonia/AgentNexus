package com.zwbd.agentnexus.sdui.dto;

import java.util.List;
import java.util.Map;

public record TelemetryTrendsResponse(
        String deviceId,
        String range,
        String bucket,
        int pointCount,
        Map<String, Map<String, List<TelemetryTrendPoint>>> series) {
}
