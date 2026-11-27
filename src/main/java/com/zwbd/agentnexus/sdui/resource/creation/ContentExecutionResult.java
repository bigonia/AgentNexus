package com.zwbd.agentnexus.sdui.resource.creation;

import java.util.Map;

/** Confirmation is about the documented command/transfer boundary, never physical playback completion. */
public record ContentExecutionResult(boolean ok, String error, Map<String, Object> detail) {
    public static ContentExecutionResult success(Map<String, Object> detail) {
        return new ContentExecutionResult(true, null, detail);
    }
    public static ContentExecutionResult failure(String error, String reason) {
        return new ContentExecutionResult(false, error, Map.of("reason", reason == null ? error : reason));
    }
}
