package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.v2.display.LocalPageService;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/sdui/devices/{deviceId}/local-pages")
@RequiredArgsConstructor
public class LocalPageController {
    private final LocalPageService pages;
    private final OwnedDeviceQuery devices;
    private final com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor tasks;
    private final com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenants;
    private java.util.concurrent.CompletableFuture<ApiResponse<PlatformRequestService.Outcome>> execute(
            String device, java.util.function.Supplier<java.util.concurrent.CompletableFuture<PlatformRequestService.Outcome>> operation) {
        return tasks.submit(device, "local-page.manage", () -> tenants.callWith(device, () -> operation.get().join())).thenApply(ApiResponse::ok);
    }
    private void owns(String device) {
        if (devices.findOwned(device).isEmpty()) throw new IllegalArgumentException("设备不存在或不属于当前账号");
    }
    public record Patch(Map<String, Object> values) {}
    @GetMapping("/front")
    public ApiResponse<Map<String, Object>> front(@PathVariable String deviceId) {
        owns(deviceId);
        return ApiResponse.ok(Map.of("deviceId", deviceId, "front", pages.front(deviceId).<Object>map(value -> value).orElse(Map.of())));
    }
    @PostMapping("/query")
    public java.util.concurrent.CompletableFuture<ApiResponse<PlatformRequestService.Outcome>> query(@PathVariable String deviceId) {
        owns(deviceId); return execute(deviceId, () -> pages.query(deviceId));
    }
    @PostMapping("/{pageId}/show")
    public java.util.concurrent.CompletableFuture<ApiResponse<PlatformRequestService.Outcome>> show(@PathVariable String deviceId, @PathVariable String pageId) {
        owns(deviceId); return execute(deviceId, () -> pages.show(deviceId, pageId));
    }
    @PatchMapping("/{pageId}")
    public java.util.concurrent.CompletableFuture<ApiResponse<PlatformRequestService.Outcome>> patch(@PathVariable String deviceId, @PathVariable String pageId, @RequestBody Patch request) {
        owns(deviceId);
        if (request.values() == null || request.values().isEmpty()) throw new IllegalArgumentException("values 不能为空");
        Map<String, String> values = new java.util.LinkedHashMap<>();
        request.values().forEach((key, value) -> {
            if (!(value instanceof String text)) throw new IllegalArgumentException("页面变量值必须是字符串");
            values.put(key, text);
        });
        return execute(deviceId, () -> pages.patch(deviceId, pageId, values));
    }
}
