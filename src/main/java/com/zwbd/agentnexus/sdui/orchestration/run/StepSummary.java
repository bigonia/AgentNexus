package com.zwbd.agentnexus.sdui.orchestration.run;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Domain fact summarizing one executed step for diagnostics and persistence. */
public record StepSummary(int index, String action, String target, String status,
                          Map<String, Object> detail,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String error) {
    public StepSummary {
        // Details may intentionally contain null values (for example, an unset UI binding).
        // Map.copyOf rejects those values and can turn an otherwise successful step into a failure.
        detail = detail == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(detail));
    }
}
