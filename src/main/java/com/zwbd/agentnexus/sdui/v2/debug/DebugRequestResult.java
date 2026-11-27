package com.zwbd.agentnexus.sdui.v2.debug;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Application result for one device debug operation. */
public record DebugRequestResult(String requestId, String name, boolean ok, String error,
                                 boolean declared, boolean reachable, Map<String, Object> extra) {
    public DebugRequestResult {
        extra = extra == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(extra));
    }
}
