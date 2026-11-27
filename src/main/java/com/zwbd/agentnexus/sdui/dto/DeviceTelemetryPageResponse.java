package com.zwbd.agentnexus.sdui.dto;

import java.util.List;

/** Stable API projection for a page of device telemetry. */
public record DeviceTelemetryPageResponse(
        List<SduiDeviceTelemetryResponse> content,
        int page,
        int size,
        long totalElements,
        int totalPages,
        boolean first,
        boolean last,
        boolean empty) {
}
