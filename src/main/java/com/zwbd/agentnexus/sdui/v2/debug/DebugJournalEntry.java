package com.zwbd.agentnexus.sdui.v2.debug;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** One request entry retained in the device-debug ring buffer. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DebugJournalEntry(String requestId, String name, Map<String, Object> params,
                                boolean ok, String error, boolean declared,
                                @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, Object> detail,
                                String at) {
    public DebugJournalEntry {
        params = params == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(params));
        detail = detail == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(detail));
    }
}
