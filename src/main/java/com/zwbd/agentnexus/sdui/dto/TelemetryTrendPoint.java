package com.zwbd.agentnexus.sdui.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record TelemetryTrendPoint(String ts, Number avg, Number min, Number max) {
}
