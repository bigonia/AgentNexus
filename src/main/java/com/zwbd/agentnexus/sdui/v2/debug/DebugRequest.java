package com.zwbd.agentnexus.sdui.v2.debug;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Request to dispatch one named device operation from the debug console. */
public record DebugRequest(String name, Map<String, Object> params) {
    public DebugRequest {
        params = params == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(params));
    }
}
