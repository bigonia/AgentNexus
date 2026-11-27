package com.zwbd.agentnexus.sdui.device.model;

import java.util.List;

/** Application pagination metadata for telemetry samples. */
public record DeviceTelemetryPage(List<DeviceTelemetryView> content, int page, int size,
                                  long totalElements, int totalPages,
                                  boolean first, boolean last, boolean empty) { }
