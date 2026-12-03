package com.zwbd.agentnexus.sdui.controller;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.v2.local.DeviceTimeService;
import com.zwbd.agentnexus.sdui.v2.local.RgbSyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
@RestController
@RequestMapping("/api/v1/sdui/devices/{deviceId}")
@RequiredArgsConstructor
public class DeviceTimeController {
    private final DeviceTimeService time;
    private final RgbSyncService rgb;
    public record Stop(String effectId, long revision) {}
    @GetMapping("/time")
    public ApiResponse<JsonNode> time(@PathVariable String deviceId) {
        return ApiResponse.ok(time.status(deviceId));
    }
    @PostMapping("/time/sync")
    public ApiResponse<Boolean> sync(@PathVariable String deviceId) {
        time.synchronize(deviceId);
        return ApiResponse.ok(true);
    }
    @PutMapping("/rgb-sync")
    public ApiResponse<JsonNode> set(@PathVariable String deviceId, @RequestBody ObjectNode body) {
        return ApiResponse.ok(rgb.set(deviceId, body));
    }
    @GetMapping("/rgb-sync")
    public ApiResponse<JsonNode> status(@PathVariable String deviceId) {
        return ApiResponse.ok(rgb.status(deviceId));
    }
    @GetMapping("/rgb-sync/desired")
    public ApiResponse<JsonNode> desired(@PathVariable String deviceId) {
        return ApiResponse.ok(rgb.desired(deviceId));
    }
    @PostMapping("/rgb-sync/stop")
    public ApiResponse<JsonNode> stop(@PathVariable String deviceId, @RequestBody Stop body) {
        return ApiResponse.ok(rgb.stop(deviceId, body.effectId(), body.revision()));
    }
}
