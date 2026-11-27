package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.orchestration.run.BusinessRunQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;


/** HTTP adapter for read-only business execution history and idempotency lookup. */
@RestController
@RequestMapping("/api/v1/sdui")
@RequiredArgsConstructor
public class BusinessRunController {

    private final BusinessRunQueryService runs;

    @GetMapping("/devices/{deviceId}/runs")
    public ApiResponse<BusinessRunQueryService.RecentRuns> recentOfDevice(
            @PathVariable String deviceId,
            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(runs.recentOfDevice(deviceId, limit));
    }

    @GetMapping("/runs/{runId}")
    public ApiResponse<BusinessRunQueryService.RunProjection> get(@PathVariable String runId) {
        return runs.find(runId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "run not found: " + runId));
    }

    @GetMapping("/devices/{deviceId}/runs/by-invocation")
    public ApiResponse<BusinessRunQueryService.RunProjection> byInvocation(@PathVariable String deviceId,
                                                          @RequestParam String invocationId) {
        return runs.findByInvocationId(deviceId, invocationId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400,
                        "run not found for invocation: " + invocationId));
    }
}
