package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperationCatalog;
import com.zwbd.agentnexus.sdui.v2.debug.DebugRequest;
import com.zwbd.agentnexus.sdui.v2.debug.DebugRequestResult;
import com.zwbd.agentnexus.sdui.v2.debug.DebugViewRequest;
import com.zwbd.agentnexus.sdui.v2.debug.DebugJournalEntry;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations.AvailableRequests;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations.AudioDiagnostics;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations.AudioUploadResult;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations.RepublishResult;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations.RequestHistory;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations.ViewState;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations.BusinessConfigStatus;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations.TransportDiagnostics;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;


/** HTTP adapter for device debugging operations. */
@RestController
@RequestMapping("/api/v1/sdui/debug")
@RequiredArgsConstructor
public class DebugController {

    public record AudioTtsRequest(@NotBlank @Size(max = 500) String text) { }

    private final DebugOperations debug;

    @ExceptionHandler(DebugOperationCatalog.Rejected.class)
    public ApiResponse<Void> rejectedOperation(
            DebugOperationCatalog.Rejected rejected) {
        return ApiResponse.error(40000, rejected.getMessage());
    }

    @PostMapping("/{deviceId}/request")
    public ApiResponse<DebugRequestResult> request(@PathVariable String deviceId,
                                                    @RequestBody DebugRequest request) {
        return ApiResponse.ok(debug.request(deviceId, request));
    }

    @PostMapping("/{deviceId}/view")
    public ApiResponse<DebugRequestResult> publishView(@PathVariable String deviceId,
                                                        @RequestBody DebugViewRequest request) {
        return ApiResponse.ok(debug.publishView(deviceId, request));
    }

    @PostMapping(value = "/{deviceId}/view/image", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ApiResponse<DebugRequestResult> publishImage(@PathVariable String deviceId, @RequestBody byte[] file) {
        if (file.length == 0 || file.length > 1048576) return ApiResponse.error(40000, "图片文件必须为 1–1048576 字节");
        return ApiResponse.ok(debug.publishImage(deviceId, file));
    }

    @PostMapping(value = "/{deviceId}/view/frame", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ApiResponse<DebugRequestResult> sendViewFrame(@PathVariable String deviceId,
                                                          @RequestBody byte[] frame) {
        return ApiResponse.ok(debug.sendViewFrame(deviceId, frame));
    }

    @PostMapping("/{deviceId}/view/complete")
    public ApiResponse<DebugRequestResult> completeView(@PathVariable String deviceId) {
        return ApiResponse.ok(debug.completeView(deviceId));
    }

    @GetMapping("/{deviceId}/view/state")
    public ApiResponse<ViewState> viewState(@PathVariable String deviceId) {
        return ApiResponse.ok(debug.viewState(deviceId));
    }

    @GetMapping("/{deviceId}/business/config-status")
    public ApiResponse<BusinessConfigStatus> businessConfigStatus(@PathVariable String deviceId) {
        return ApiResponse.ok(debug.businessConfigStatus(deviceId));
    }

    @GetMapping("/{deviceId}/transport/diagnostics")
    public ApiResponse<TransportDiagnostics> transportDiagnostics(@PathVariable String deviceId) {
        return ApiResponse.ok(debug.transportDiagnostics(deviceId));
    }

    @GetMapping("/{deviceId}/audio/state")
    public ApiResponse<AudioDiagnostics> audioDiagnostics(@PathVariable String deviceId) {
        return ApiResponse.ok(debug.audioDiagnostics(deviceId));
    }

    @PostMapping(value = "/{deviceId}/audio/downlink", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ApiResponse<AudioUploadResult> sendDownlinkAudio(@PathVariable String deviceId,
                                                             @RequestBody byte[] pcm) {
        AudioUploadResult result = debug.sendAudio(deviceId, pcm);
        return result.ok() ? ApiResponse.ok(result) : ApiResponse.error(40000, result.error());
    }

    @GetMapping("/{deviceId}/audio/recording/state")
    public ApiResponse<DebugOperations.RecordingState> recordingState(@PathVariable String deviceId) {
        return ApiResponse.ok(debug.recordingState(deviceId));
    }

    @PostMapping("/{deviceId}/audio/recording/result")
    public ApiResponse<DebugOperations.RecordingResult> recordingResult(@PathVariable String deviceId) {
        return ApiResponse.ok(debug.finishRecording(deviceId));
    }

    @PostMapping("/{deviceId}/audio/tts")
    public ApiResponse<AudioUploadResult> synthesizeAndSendAudio(@PathVariable String deviceId,
                                                                  @Valid @RequestBody AudioTtsRequest request) {
        AudioUploadResult result = debug.synthesizeAndSendAudio(deviceId, request.text());
        return result.ok() ? ApiResponse.ok(result) : ApiResponse.error(40000, result.error());
    }

    @PostMapping("/{deviceId}/audio/tone/{tone}")
    public ApiResponse<AudioUploadResult> sendTestTone(@PathVariable String deviceId, @PathVariable String tone) {
        AudioUploadResult result = debug.sendTestTone(deviceId, tone);
        return result.ok() ? ApiResponse.ok(result) : ApiResponse.error(40000, result.error());
    }

    @DeleteMapping("/{deviceId}/view/state")
    public ApiResponse<ViewState> clearViewState(@PathVariable String deviceId) {
        return ApiResponse.ok(debug.clearViewState(deviceId));
    }

    @PostMapping("/{deviceId}/view/republish")
    public ApiResponse<RepublishResult> republishView(@PathVariable String deviceId) {
        return ApiResponse.ok(debug.republishView(deviceId));
    }

    @GetMapping("/{deviceId}/requests")
    public ApiResponse<AvailableRequests> availableRequests(@PathVariable String deviceId) {
        return ApiResponse.ok(debug.availableRequests(deviceId));
    }

    @GetMapping("/{deviceId}/requests/history")
    public ApiResponse<RequestHistory> requestHistory(@PathVariable String deviceId,
                                                            @RequestParam(defaultValue = "20") int limit) {
        return ApiResponse.ok(debug.requestHistory(deviceId, limit));
    }

    @GetMapping("/{deviceId}/requests/{requestId}")
    public ApiResponse<DebugJournalEntry> requestDetail(@PathVariable String deviceId,
                                                         @PathVariable String requestId) {
        return debug.requestDetail(deviceId, requestId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "request not found: " + requestId));
    }

}
