package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.v2.display.DevicePageCatalogService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/sdui/devices/{deviceId}/pages")
@RequiredArgsConstructor
public class DevicePageCatalogController {
    private final DevicePageCatalogService pages;
    private final com.zwbd.agentnexus.sdui.resource.device.CustomPageManagementService management;
    public record RemoveModule(boolean confirm) {}

    @org.springframework.web.bind.annotation.DeleteMapping("/modules/{hash}")
    public ApiResponse<com.zwbd.agentnexus.sdui.resource.device.CustomPageManagementService.Removal> remove(
            @PathVariable String deviceId, @PathVariable String hash,
            @org.springframework.web.bind.annotation.RequestBody RemoveModule request) {
        return ApiResponse.ok(management.removeModule(deviceId, hash, request.confirm()));
    }

    @GetMapping
    public ApiResponse<DevicePageCatalogService.Catalog> catalog(@PathVariable String deviceId) {
        return ApiResponse.ok(pages.catalog(deviceId));
    }
}
