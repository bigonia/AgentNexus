package com.zwbd.agentnexus.sdui.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.LocalDateTime;
import java.util.List;

/** External HTTP representation of a trigger outcome. */
public sealed interface ExternalTriggerResponse
        permits ExternalTriggerResponse.Accepted, ExternalTriggerResponse.Rejected {

    record Accepted(boolean accepted,
                    boolean duplicate,
                    String invocationId,
                    String runId,
                    String businessId,
                    String deploymentId,
                                        String deviceId,
                    String flowKey,
                    String triggerSource,
                    LocalDateTime startedAt,
                    String status,
                    boolean terminal,
                    Integer stoppedAtIndex,
                    String stoppedAtAction,
                    String error,
                    List<com.zwbd.agentnexus.sdui.orchestration.run.StepSummary> stepSummaries)
            implements ExternalTriggerResponse {
        public Accepted {
            stepSummaries = stepSummaries == null ? List.of() : List.copyOf(stepSummaries);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    record Rejected(boolean accepted,
                    String error,
                    String message,
                    List<String> details) implements ExternalTriggerResponse {
        public Rejected {
            details = details == null ? List.of() : List.copyOf(details);
        }
    }
}
