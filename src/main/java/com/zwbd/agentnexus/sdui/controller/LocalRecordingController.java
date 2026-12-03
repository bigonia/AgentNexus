package com.zwbd.agentnexus.sdui.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.v2.local.LocalRecordingService;
import com.zwbd.agentnexus.sdui.v2.local.LocalRecordingStore;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/sdui/devices/{deviceId}/recordings")
@RequiredArgsConstructor
public class LocalRecordingController {
    private final LocalRecordingService service;
    public record StartRequest(String recordingId, String context) {}
    @GetMapping
    public ApiResponse<List<LocalRecordingStore.Recording>> list(@PathVariable String deviceId,
            @RequestParam(defaultValue = "") String after, @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(service.list(deviceId, after, limit));
    }
    @GetMapping("/{id}")
    public ApiResponse<LocalRecordingStore.Recording> get(@PathVariable String deviceId, @PathVariable String id) {
        return ApiResponse.ok(service.get(deviceId, id));
    }
    @PostMapping
    public ApiResponse<Map<String, Object>> start(@PathVariable String deviceId, @RequestBody StartRequest request) {
        return ApiResponse.ok(service.start(deviceId, request.recordingId(), request.context()));
    }
    @PostMapping("/refresh")
    public ApiResponse<Boolean> refresh(@PathVariable String deviceId) {
        service.reconcileAsync(deviceId);
        return ApiResponse.ok(true);
    }
    @PostMapping("/{id}/refresh")
    public ApiResponse<JsonNode> refreshOne(@PathVariable String deviceId, @PathVariable String id) {
        return ApiResponse.ok(service.refresh(deviceId, id));
    }
    @PostMapping("/{id}/stop")
    public ApiResponse<Map<String, Object>> stop(@PathVariable String deviceId, @PathVariable String id) {
        return ApiResponse.ok(service.stop(deviceId, id));
    }
    @PostMapping("/{id}/download")
    public ApiResponse<LocalRecordingStore.Recording> download(@PathVariable String deviceId, @PathVariable String id) {
        return ApiResponse.ok(service.download(deviceId, id));
    }
    @PostMapping("/{id}/archive")
    public ApiResponse<Map<String, Object>> archive(@PathVariable String deviceId, @PathVariable String id) {
        return ApiResponse.ok(service.archive(deviceId, id));
    }
    @DeleteMapping("/{id}/source")
    public ApiResponse<Boolean> remove(@PathVariable String deviceId, @PathVariable String id) {
        service.remove(deviceId, id);
        return ApiResponse.ok(true);
    }
    @GetMapping("/{id}/audio")
    public ResponseEntity<FileSystemResource> audio(@PathVariable String deviceId, @PathVariable String id) {
        return ResponseEntity.ok()
                .header("Content-Type", "audio/wav")
                .header("Content-Disposition", "attachment; filename=recording.wav")
                .body(new FileSystemResource(service.audio(deviceId, id)));
    }
}
