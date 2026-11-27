package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncJobService.JobView;

import java.time.LocalDateTime;

public record ResourceImportJobResponse(String jobId, String deviceId, String resourceId, String sha256,
                                        String type, Long size, String state, String phase, Long safeOffset,
                                        int progressPercent, boolean cancelRequested, boolean cleanupPending,
                                        String cancelOutcome, LocalDateTime nextAttemptAt, String error, LocalDateTime createdAt,
                                        LocalDateTime updatedAt) {
    public static ResourceImportJobResponse from(JobView job) {
        return new ResourceImportJobResponse(job.jobId(), job.deviceId(), job.resourceId(), job.sha256(),
                job.type(), job.size(), job.state(), job.phase(), job.safeOffset(), job.progressPercent(),
                job.cancelRequested(), job.cleanupPending(), job.cancelOutcome(), job.nextAttemptAt(), job.error(),
                job.createdAt(), job.updatedAt());
    }
}
