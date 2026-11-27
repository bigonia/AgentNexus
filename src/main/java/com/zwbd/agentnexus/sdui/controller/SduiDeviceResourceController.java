package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService;
import com.zwbd.agentnexus.sdui.resource.device.ResourceConsumptionService;
import com.zwbd.agentnexus.sdui.resource.device.ResourceRemovalService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncService;
import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.concurrent.CompletableFuture;

@RestController
@RequestMapping("/api/v1/sdui/devices/{deviceId}")
@RequiredArgsConstructor
public class SduiDeviceResourceController {
    private final DeviceResourceService resources;
    private final ResourceSyncService imports;
    private final ResourceConsumptionService consumption;
    private final ResourceRemovalService removal;
    private final SdInventoryReconciler reconciler;
    private final com.zwbd.agentnexus.sdui.resource.catalog.ResourceUploadService uploads;

    @PostMapping(value = "/resources/upload", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService.ResourceDetail> upload(
            @PathVariable String deviceId, @RequestParam String type,
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file) {
        resources.assertOwnedDevice(deviceId);
        try { return ApiResponse.ok(uploads.createForDevice(deviceId, type, file)); }
        catch (IllegalArgumentException error) { return ApiResponse.error(40000, error.getMessage()); }
        catch (com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService.DuplicateResourceException error) {
            return ApiResponse.error(40900, "resource already exists");
        } catch (java.io.IOException error) { return ApiResponse.error(40000, "unable to read uploaded resource"); }
    }

    @GetMapping("/resources")
    public ApiResponse<DeviceResourceService.DeviceResourcesView> list(@PathVariable String deviceId) {
        try {
            return ApiResponse.ok(resources.snapshot(deviceId));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40400, e.getMessage());
        }
    }

    @PostMapping("/resources/refresh")
    public CompletableFuture<ApiResponse<SdInventoryReconciler.ReconcileResult>> refresh(@PathVariable String deviceId) {
        try {
            resources.assertOwnedDevice(deviceId);
            return reconciler.reconcile(deviceId).thenApply(result -> result.complete()
                    ? ApiResponse.ok(result)
                    : ApiResponse.error(40900, result.reason() == null ? "resource refresh failed" : result.reason()));
        } catch (IllegalArgumentException e) {
            return CompletableFuture.completedFuture(ApiResponse.error(40400, e.getMessage()));
        }
    }

    @PostMapping("/resource-imports")
    public ApiResponse<ResourceImportJobResponse> importResource(@PathVariable String deviceId, @RequestBody ImportRequest request) {
        try {
            if (request == null || request.resourceId() == null || request.resourceId().isBlank()) {
                return ApiResponse.error(40000, "resourceId is required");
            }
            return ApiResponse.ok(ResourceImportJobResponse.from(imports.ensurePresent(deviceId, request.resourceId())));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40400, e.getMessage());
        } catch (IllegalStateException e) {
            return ApiResponse.error(40900, e.getMessage());
        }
    }

    @GetMapping("/resource-imports")
    public ApiResponse<List<ResourceImportJobResponse>> imports(@PathVariable String deviceId) {
        try {
            return ApiResponse.ok(imports.listJobs(deviceId).stream()
                    .filter(job -> "transfer".equals(job.kind())).map(ResourceImportJobResponse::from).toList());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40400, e.getMessage());
        }
    }

    @DeleteMapping("/resources/{sha256}")
    public CompletableFuture<ApiResponse<ResourceRemovalService.RemovalResult>> remove(
            @PathVariable String deviceId, @PathVariable String sha256,
            @RequestParam(required = false) Long timeoutMs) {
        try {
            return removal.remove(deviceId, sha256, timeoutMs == null ? 30_000 : timeoutMs)
                    .thenApply(result -> result.removed() ? ApiResponse.ok(result)
                            : ApiResponse.error(40900, result.error()));
        } catch (IllegalArgumentException e) {
            return CompletableFuture.completedFuture(ApiResponse.error(40000, e.getMessage()));
        } catch (IllegalStateException e) {
            return CompletableFuture.completedFuture(ApiResponse.error(40900, e.getMessage()));
        }
    }

    @PostMapping("/resources/{sha256}/show")
    public CompletableFuture<ApiResponse<ResourceConsumptionService.ConsumptionResult>> show(
            @PathVariable String deviceId, @PathVariable String sha256,
            @RequestParam(required = false) Long timeoutMs) {
        try {
            return consumption.show(deviceId, sha256, timeoutMs).thenApply(ApiResponse::ok);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return CompletableFuture.completedFuture(ApiResponse.error(40900, e.getMessage()));
        }
    }

    @PostMapping("/resources/{sha256}/play")
    public CompletableFuture<ApiResponse<ResourceConsumptionService.ConsumptionResult>> play(
            @PathVariable String deviceId, @PathVariable String sha256,
            @RequestParam(required = false) Long timeoutMs) {
        try {
            return consumption.play(deviceId, sha256, timeoutMs).thenApply(ApiResponse::ok);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return CompletableFuture.completedFuture(ApiResponse.error(40900, e.getMessage()));
        }
    }

    @PostMapping("/resource-audio/stop")
    public CompletableFuture<ApiResponse<ResourceConsumptionService.ConsumptionResult>> stopAudio(
            @PathVariable String deviceId, @RequestParam(required = false) Long timeoutMs) {
        return consumption.stop(deviceId, timeoutMs).thenApply(ApiResponse::ok);
    }

    @GetMapping("/resource-audio")
    public CompletableFuture<ApiResponse<ResourceConsumptionService.ConsumptionResult>> audioStatus(
            @PathVariable String deviceId, @RequestParam(required = false) Long timeoutMs) {
        return consumption.audioStatus(deviceId, timeoutMs).thenApply(ApiResponse::ok);
    }

    @GetMapping("/resource-display")
    public CompletableFuture<ApiResponse<ResourceConsumptionService.ConsumptionResult>> displayStatus(
            @PathVariable String deviceId, @RequestParam(required = false) Long timeoutMs) {
        return consumption.displayStatus(deviceId, timeoutMs).thenApply(ApiResponse::ok);
    }

    public record ImportRequest(String resourceId) {}
}
