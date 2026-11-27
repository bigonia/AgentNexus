package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.device.model.TelemetryTrendView;
import com.zwbd.agentnexus.sdui.dto.TelemetryTrendPoint;
import com.zwbd.agentnexus.sdui.dto.TelemetryTrendsResponse;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

final class TelemetryTrendsResponseMapper {
    private TelemetryTrendsResponseMapper() { }

    static TelemetryTrendsResponse from(TelemetryTrendView view) {
        Map<String, Map<String, List<TelemetryTrendPoint>>> series = view.series().entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey,
                        entry -> entry.getValue().entrySet().stream().collect(Collectors.toMap(
                                Map.Entry::getKey, values -> values.getValue().stream()
                                        .map(point -> new TelemetryTrendPoint(point.ts(), point.avg(), point.min(), point.max()))
                                        .toList()))));
        return new TelemetryTrendsResponse(view.deviceId(), view.range(), view.bucket(), view.pointCount(), series);
    }
}
