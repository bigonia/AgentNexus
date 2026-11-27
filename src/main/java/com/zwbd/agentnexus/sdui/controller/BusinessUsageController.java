package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService;
import com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService.AppProjection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService.InstanceProjection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService.ExportProjection;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Read-only runtime view of installed business instances for AI and external consumers. */
@RestController
@RequestMapping("/api/v1/sdui")
@RequiredArgsConstructor
public class BusinessUsageController {

    private final BusinessUsageQueryService usage;

    /** Lists only devices whose current tenant-owned deployment was successfully installed. */
    @GetMapping("/ai/apps")
    public ApiResponse<List<AppProjection>> applications() {
        return ApiResponse.ok(usage.applications());
    }

    /** Reads one installed frozen instance; drafts are never projected into the runtime view. */
    @GetMapping("/ai/apps/{businessId}/instances/{deviceId}")
    public ApiResponse<InstanceProjection> instance(@PathVariable String businessId,
                                                    @PathVariable String deviceId) {
        return usage.instance(businessId, deviceId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400,
                        "installed business instance not found: " + businessId + " / " + deviceId));
    }

    /** Static integration template; the credential field is deliberately empty. */
    @GetMapping("/ai/apps/{businessId}/export")
    public ApiResponse<ExportProjection> export(@PathVariable String businessId) {
        return usage.export(businessId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "installed business not found: " + businessId));
    }
    @GetMapping("/deployments/{deploymentId}/export")
    public ApiResponse<ExportProjection> exportDeployment(@PathVariable String deploymentId) {
        try {
            return usage.exportDeployment(deploymentId).map(ApiResponse::ok)
                    .orElseGet(() -> ApiResponse.error(40400, "deployment not found: " + deploymentId));
        } catch (IllegalStateException e) {
            return ApiResponse.error(40900, e.getMessage());
        }
    }

}
