package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService.CredentialProjection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService.CredentialExportProjection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService.DeploymentPageProjection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService.DeploymentStatusProjection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService.InstallProjection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService.PreflightProjection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.FreezeDeploymentRequest;
import com.zwbd.agentnexus.sdui.orchestration.trigger.FreezeOutcome;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;


/** HTTP adapter for business deployment, installation, status, and credential views. */
@RestController
@RequestMapping("/api/v1/sdui")
@RequiredArgsConstructor
public class DeploymentController {

    public record DeviceBusinessOrderRequest(List<String> instanceOrder) { }

    private final DeploymentManagementService deployments;
    private final com.zwbd.agentnexus.sdui.orchestration.run.BusinessRunQueryService runs;

    @GetMapping("/deployments/{deploymentId}/runs")
    public ApiResponse<?> runs(@PathVariable String deploymentId, @RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "20") int size) {
        if (deployments.status(deploymentId).isEmpty()) return ApiResponse.error(40400, "deployment not found");
        try { return ApiResponse.ok(runs.pageOfDeployment(deploymentId, page, size)); }
        catch (IllegalArgumentException e) { return ApiResponse.error(40000, e.getMessage()); }
    }

    @PostMapping("/deployments/{deploymentId}/devices/{deviceId}/install")
    public ApiResponse<?> installDevice(@PathVariable String deploymentId, @PathVariable String deviceId) {
        try { return ApiResponse.ok(deployments.installDevice(deploymentId, deviceId)); }
        catch (IllegalArgumentException e) { return ApiResponse.error(40000, e.getMessage()); }
    }

    @PostMapping("/deployments/{deploymentId}/devices/{deviceId}/uninstall")
    public ApiResponse<?> uninstallDevice(@PathVariable String deploymentId, @PathVariable String deviceId) {
        try { return ApiResponse.ok(deployments.uninstallDevice(deploymentId, deviceId)); }
        catch (IllegalArgumentException e) { return ApiResponse.error(40000, e.getMessage()); }
    }

    @GetMapping("/devices/{deviceId}/business-order")
    public ApiResponse<DeploymentManagementService.DeviceBusinessOrderProjection> deviceBusinessOrder(
            @PathVariable String deviceId) {
        return ApiResponse.ok(deployments.deviceBusinessOrder(deviceId));
    }

    @PostMapping("/devices/{deviceId}/business-order")
    public ApiResponse<DeploymentManagementService.DeviceBusinessOrderProjection> setDeviceBusinessOrder(
            @PathVariable String deviceId, @RequestBody(required = false) DeviceBusinessOrderRequest request) {
        try {
            if (request == null || request.instanceOrder() == null) {
                return ApiResponse.error(40000, "instanceOrder is required");
            }
            return ApiResponse.ok(deployments.setDeviceBusinessOrder(deviceId, request.instanceOrder()));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40000, e.getMessage());
        } catch (IllegalStateException e) {
            return ApiResponse.error(40900, e.getMessage());
        }
    }

    @GetMapping("/deployments")
    public ApiResponse<DeploymentPageProjection> list(@RequestParam(defaultValue = "0") int page,
                                                       @RequestParam(defaultValue = "20") int size,
                                                       @RequestParam(required = false) String businessId) {
        try {
            return ApiResponse.ok(businessId == null || businessId.isBlank()
                    ? deployments.recent(page, size)
                    : deployments.recentOfBusiness(businessId, page, size));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40000, e.getMessage());
        }
    }

    @PostMapping("/businesses/{businessId}/deployments")
    public ApiResponse<Object> deploy(@PathVariable String businessId,
                                      @RequestBody(required = false) FreezeDeploymentRequest request) {
        FreezeDeploymentRequest bindings = request == null
                ? new FreezeDeploymentRequest(null, null, null) : request;
        if (bindings.expectedRevision() == null || bindings.expectedRevision() < 1) {
            return ApiResponse.error(40000, "expectedRevision must be a positive edit revision");
        }
        try {
            FreezeOutcome outcome = deployments.freeze(businessId,
                    bindings.localDeviceId(), bindings.targetDeviceIds(), bindings.expectedRevision());
            if (outcome instanceof FreezeOutcome.Frozen frozen) {
                return ApiResponse.ok(new DeploymentManagementService.DeployProjection(frozen, deployments.install(frozen.deploymentId())));
            }
            FreezeOutcome.Rejected rejected = (FreezeOutcome.Rejected) outcome;
            if (FreezeOutcome.Codes.EDIT_CONFLICT.equals(rejected.code())) {
                return ApiResponse.error(40900, rejected.message(), rejected);
            }
            return ApiResponse.error(40000, rejected.message(), rejected);
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40000, e.getMessage());
        }
    }

    @GetMapping("/deployments/{deploymentId}/preflight")
    public ApiResponse<PreflightProjection> preflight(@PathVariable String deploymentId) {
        try {
            return ApiResponse.ok(deployments.preflight(deploymentId));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40400, e.getMessage());
        }
    }

    @PostMapping("/deployments/{deploymentId}/install")
    public ApiResponse<InstallProjection> install(@PathVariable String deploymentId) {
        try {
            return ApiResponse.ok(deployments.install(deploymentId));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40400, e.getMessage());
        }
    }

    @PostMapping("/deployments/{deploymentId}/uninstall")
    public ApiResponse<DeploymentManagementService.UninstallProjection> uninstall(
            @PathVariable String deploymentId) {
        try {
            return ApiResponse.ok(deployments.uninstall(deploymentId));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40400, e.getMessage());
        }
    }

    @GetMapping("/deployments/{deploymentId}")
    public ApiResponse<DeploymentStatusProjection> status(@PathVariable String deploymentId) {
        return deployments.status(deploymentId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "deployment not found: " + deploymentId));
    }

    @GetMapping("/deployments/{deploymentId}/snapshot")
    public ApiResponse<DeploymentManagementService.DeploymentBusinessSnapshotProjection> businessSnapshot(
            @PathVariable String deploymentId) {
        return deployments.businessSnapshot(deploymentId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "deployment not found: " + deploymentId));
    }

    @DeleteMapping("/deployments/{deploymentId}")
    public ApiResponse<?> delete(@PathVariable String deploymentId) {
        try {
            deployments.delete(deploymentId);
            return ApiResponse.ok(java.util.Map.of("deploymentId", deploymentId, "deleted", true));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40400, e.getMessage());
        } catch (IllegalStateException e) {
            return ApiResponse.error(40900, e.getMessage());
        }
    }

    @GetMapping("/deployments/{deploymentId}/credential")
    public ApiResponse<CredentialProjection> credential(@PathVariable String deploymentId) {
        return deployments.credential(deploymentId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "deployment not found: " + deploymentId));
    }

    @PostMapping("/deployments/{deploymentId}/credential/export")
    public ApiResponse<CredentialExportProjection> exportCredential(@PathVariable String deploymentId) {
        try {
            return deployments.exportCredential(deploymentId).map(ApiResponse::ok)
                    .orElseGet(() -> ApiResponse.error(40400, "deployment not found: " + deploymentId));
        } catch (IllegalStateException e) {
            return ApiResponse.error(40900, e.getMessage());
        }
    }
}
