package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.device.runtime.TerminalRuntimeService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/sdui/devices/{deviceId}")
public class TerminalRuntimeController {
    public record OrderRequest(List<String> deploymentIds) { }
    private final TerminalRuntimeService runtime;

    @GetMapping("/runtime-status")
    public ApiResponse<TerminalRuntimeService.Status> status(@PathVariable String deviceId) {
        return ApiResponse.ok(runtime.status(deviceId));
    }

    @PutMapping("/runtime-status/business-order")
    public ApiResponse<TerminalRuntimeService.Status> order(@PathVariable String deviceId,
                                                           @RequestBody OrderRequest request) {
        try {
            return ApiResponse.ok(runtime.setBusinessOrder(deviceId, request.deploymentIds()));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40000, e.getMessage());
        } catch (IllegalStateException e) {
            return ApiResponse.error(40900, e.getMessage());
        }
    }
}
