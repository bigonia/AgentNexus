package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.device.LuaDeploymentService;
import com.zwbd.agentnexus.sdui.resource.device.LuaDeploymentStore.Deployment;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/sdui/devices/{deviceId}/lua-ui")
@RequiredArgsConstructor
public class LuaDeploymentController {
    private final LuaDeploymentService deployments;
    public record Release(String requestId, String mode, String resourceId, String replaceId) {}
    public record Restart(boolean confirm) {}
    public record Rollback(String requestId) {}
    public record History(boolean online, List<Deployment> deployments) {}

    @GetMapping("/resources")
    public ApiResponse<List<ResourceCatalogService.ResourceView>> resources(@PathVariable String deviceId) {
        return ApiResponse.ok(deployments.resources(deviceId));
    }
    @GetMapping("/deployments")
    public ApiResponse<History> history(@PathVariable String deviceId) {
        var history = deployments.history(deviceId);
        return ApiResponse.ok(new History(deployments.online(deviceId), history));
    }
    @PostMapping("/deployments")
    public ApiResponse<Deployment> deploy(@PathVariable String deviceId, @RequestBody Release request) {
        return ApiResponse.ok(request.replaceId() == null
                ? deployments.deploy(deviceId, request.requestId(), request.mode(), request.resourceId())
                : deployments.replaceWaiting(deviceId, request.replaceId(), request.requestId(), request.mode(), request.resourceId()));
    }
    @PostMapping("/deployments/{id}/restart")
    public ApiResponse<Deployment> restart(@PathVariable String deviceId, @PathVariable String id, @RequestBody Restart request) {
        return ApiResponse.ok(deployments.restart(deviceId, id, request.confirm()));
    }
    @PostMapping("/deployments/{id}/rollback")
    public ApiResponse<Deployment> rollback(@PathVariable String deviceId, @PathVariable String id, @RequestBody Rollback request) {
        return ApiResponse.ok(deployments.rollback(deviceId, id, request.requestId()));
    }
    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public ApiResponse<Void> rejected(RuntimeException error) { return ApiResponse.error(40900, error.getMessage()); }
}
