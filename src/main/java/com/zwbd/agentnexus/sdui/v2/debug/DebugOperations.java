package com.zwbd.agentnexus.sdui.v2.debug;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;

import java.time.LocalDateTime;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Application use cases and projections exposed by the device-debug management API. */
public interface DebugOperations {
    record PrimaryView(Map<String, Object> section, String sceneId) { }
    record ScreenOwner(String businessId, String deploymentId,                        String flowKey, String triggerSource, LocalDateTime triggeredAt) { }
    record ImageSpecProjection(int width, int height, String format, long expectedBytes) { }
    record CanvasSpecProjection(int width, int height, int paletteSize, int maxFps) { }
    record ViewState(String deviceId, boolean online, String mode, long imageBytesReceived,
                     long canvasFramesReceived, long canvasFramesRejected,
                     @JsonInclude(JsonInclude.Include.NON_NULL) ImageSpecProjection imageSpec,
                     @JsonInclude(JsonInclude.Include.NON_NULL) CanvasSpecProjection canvasSpec,
                     PrimaryView primaryView, ScreenOwner screenOwnership) { }
    record RepublishResult(String deviceId, boolean online, boolean published, String error,
                           String sceneId, boolean hasSnapshot) { }
    record AvailableRequests(String deviceId, boolean online,
                             List<DebugOperationCatalog.Operation> requests, com.fasterxml.jackson.databind.JsonNode rgb) { }
    record RequestHistory(String deviceId, List<DebugJournalEntry> history) { }
    record BusinessConfigStatus(String deviceId, boolean online, boolean active, String primaryInstanceId, int instanceCount,
                                Instant appliedAt, Boolean confirmedByDevice,
                                int sceneCount, int bindingCount, List<String> sceneIds) { }
    record TransportDiagnostics(String deviceId, String counterWindow, boolean online,
                                int pendingRequests, int inFlightControl,
                                long rejectedEnvelopes, long droppedBinaryFrames,
                                long droppedCanvasFrames) { }
    record AudioDiagnostics(String deviceId, String stateWindow, boolean online,
                            @JsonInclude(JsonInclude.Include.NON_NULL)
                            AudioStreamService.StreamState stream) { }
    record AudioUploadResult(String deviceId, boolean ok, int bytesSent, int framesSent, String errorCode, String error) { }

    record RecordingState(String deviceId, boolean online, boolean active) { }
    RecordingState recordingState(String deviceId);

    record RecordingResult(String artifactId, int bytes, String text, String transcriptionError, String error) { }
    RecordingResult finishRecording(String deviceId);

    DebugRequestResult request(String deviceId, DebugRequest request);
    DebugRequestResult publishImage(String deviceId, byte[] image);
    DebugRequestResult publishView(String deviceId, DebugViewRequest request);
    DebugRequestResult sendViewFrame(String deviceId, byte[] frame);
    DebugRequestResult completeView(String deviceId);
    ViewState viewState(String deviceId);
    BusinessConfigStatus businessConfigStatus(String deviceId);
    TransportDiagnostics transportDiagnostics(String deviceId);
    AudioDiagnostics audioDiagnostics(String deviceId);
    AudioUploadResult sendAudio(String deviceId, byte[] pcm);
    AudioUploadResult synthesizeAndSendAudio(String deviceId, String text);
    AudioUploadResult sendTestTone(String deviceId, String tone);
    ViewState clearViewState(String deviceId);
    RepublishResult republishView(String deviceId);
    AvailableRequests availableRequests(String deviceId);
    RequestHistory requestHistory(String deviceId, int limit);
    Optional<DebugJournalEntry> requestDetail(String deviceId, String requestId);
}
