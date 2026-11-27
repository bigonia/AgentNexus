package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/sdui/devices/{deviceId}/scene-runtime")
public class TerminalSceneController {
    public record Enter(String sceneId) { }
    private final TerminalSceneService scenes;

    @GetMapping
    public ApiResponse<TerminalSceneService.Status> status(@PathVariable String deviceId) {
        return ApiResponse.ok(scenes.status(deviceId));
    }

    @PutMapping
    public ApiResponse<TerminalSceneService.Status> configure(@PathVariable String deviceId,
            @RequestBody TerminalSceneService.Configure request) {
        return ApiResponse.ok(scenes.configure(deviceId, request));
    }

    @PostMapping("/enter")
    public ApiResponse<TerminalSceneService.Status> enter(@PathVariable String deviceId, @RequestBody Enter request) {
        return ApiResponse.ok(scenes.enter(deviceId, request.sceneId(), false));
    }
}
