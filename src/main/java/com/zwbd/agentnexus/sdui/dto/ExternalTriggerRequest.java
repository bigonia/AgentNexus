package com.zwbd.agentnexus.sdui.dto;

import java.util.Map;
import java.util.Collections;
import java.util.LinkedHashMap;

/** JSON input for an external business trigger invocation. */
public record ExternalTriggerRequest(
        String credential,
        String idempotencyKey,
        Map<String, Object> values) {

    public ExternalTriggerRequest {
        values = values == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }
}
