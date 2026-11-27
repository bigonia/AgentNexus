package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.workflow.WorkflowInteractionRuntime;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/** Small management surface; Agent remains the authoring interface. Device paths use the owner's scope. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/sdui/devices/{deviceId}/interaction-apps")
public class InteractionEntryController {
    private final WorkflowInteractionRuntime runtime;

    @ExceptionHandler(OperationFailure.class)
    public ResponseEntity<ApiResponse<Void>> operationFailure(OperationFailure failure) {
        return ResponseEntity.status(failure.status)
                .body(ApiResponse.error(failure.status * 100, failure.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResponse<Void>> invalidArgument(IllegalArgumentException failure) {
        return ResponseEntity.badRequest().body(ApiResponse.error(40000, failure.getMessage()));
    }

    public record Settings(@NotNull @Min(1) Integer expectedSettingsRevision, @NotNull Boolean enabled, @NotNull Boolean defaultApp,
                           @NotNull @Min(0) @Max(10000) Integer order) { }
    public record Open(@NotBlank @Size(max=128) String requestId) { }

    @GetMapping
    public ApiResponse<List<Map<String,Object>>> entries(@PathVariable String deviceId) {
        return ApiResponse.ok(runtime.entries(deviceId));
    }

    @PutMapping("/{workflowId}")
    public ApiResponse<Object> settings(@PathVariable String deviceId,@PathVariable String workflowId,
                                       @Valid @RequestBody Settings request) {
        return ApiResponse.ok(runtime.settings(deviceId,workflowId,request.expectedSettingsRevision(),request.enabled(),request.defaultApp(),request.order()));
    }

    @DeleteMapping("/{workflowId}")
    public ApiResponse<Void> remove(@PathVariable String deviceId,@PathVariable String workflowId) {
        runtime.removeEntry(deviceId,workflowId); return ApiResponse.ok(null);
    }

    @PostMapping("/{workflowId}/open")
    public ApiResponse<Map<String,Object>> open(@PathVariable String deviceId,@PathVariable String workflowId,
                                               @Valid @RequestBody Open request) {
        return ApiResponse.ok(runtime.open(deviceId,workflowId,request.requestId()));
    }

    @PostMapping("/show")
    public ApiResponse<Map<String,Object>> show(@PathVariable String deviceId) {
        return ApiResponse.ok(runtime.showEntries(deviceId,0));
    }
}
