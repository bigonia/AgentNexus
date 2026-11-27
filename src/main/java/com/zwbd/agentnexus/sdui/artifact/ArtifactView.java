package com.zwbd.agentnexus.sdui.artifact;

import java.util.Map;

/** Stable artifact metadata projection; only metadata is an open document. */
public record ArtifactView(
        String artifactId,
        String artifactRef,
        String blobUrl,
        String deviceId,
        String type,
        String mimeType,
        Map<String, Object> metadata,
        String text,
        Object durationMs,
        Object sampleRate,
        int blobBytes,
        String createdAt,
        String createdAtIso) {
}
