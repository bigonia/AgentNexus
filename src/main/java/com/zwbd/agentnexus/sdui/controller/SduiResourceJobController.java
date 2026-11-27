package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncJobService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncJobService.JobView;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/sdui/resource-jobs")
@RequiredArgsConstructor
public class SduiResourceJobController {
    private final ResourceSyncJobService jobs;
    private final ResourceSyncService sync;

    @GetMapping("/{jobId}")
    public ApiResponse<ResourceImportJobResponse> get(@PathVariable String jobId) {
        JobView job = jobs.find(jobId).orElse(null);
        if (job == null || !"transfer".equals(job.kind())) {
            return ApiResponse.error(40400, "resource job not found");
        }
        try {
            return sync.findJob(job.deviceId(), jobId).filter(found -> "transfer".equals(found.kind()))
                    .map(found -> ApiResponse.ok(ResourceImportJobResponse.from(found)))
                    .orElseGet(() -> ApiResponse.error(40400, "resource job not found"));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40400, "resource job not found");
        }
    }

    @DeleteMapping("/{jobId}")
    public ApiResponse<Boolean> delete(@PathVariable String jobId) {
        JobView job = jobs.find(jobId).orElse(null);
        if (job == null || !"transfer".equals(job.kind())) return ApiResponse.error(40400, "resource job not found");
        try {
            sync.deleteJob(job.deviceId(), jobId);
            return ApiResponse.ok(true);
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40400, "resource job not found");
        } catch (IllegalStateException e) {
            return ApiResponse.error(40900, e.getMessage());
        }
    }

    @PostMapping("/{jobId}/retry")
    public ApiResponse<ResourceImportJobResponse> retry(@PathVariable String jobId) {
        JobView job = jobs.find(jobId).orElse(null);
        if (job == null || !"transfer".equals(job.kind())) return ApiResponse.error(40400, "resource job not found");
        try {
            return ApiResponse.ok(ResourceImportJobResponse.from(sync.retry(job.deviceId(), jobId)));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ApiResponse.error(40900, e.getMessage());
        }
    }

    @PostMapping("/{jobId}/cancel")
    public ApiResponse<ResourceImportJobResponse> cancel(@PathVariable String jobId) {
        JobView job = jobs.find(jobId).orElse(null);
        if (job == null || !"transfer".equals(job.kind())) return ApiResponse.error(40400, "resource job not found");
        try {
            return ApiResponse.ok(ResourceImportJobResponse.from(sync.cancel(job.deviceId(), jobId)));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ApiResponse.error(40900, e.getMessage());
        }
    }
}
