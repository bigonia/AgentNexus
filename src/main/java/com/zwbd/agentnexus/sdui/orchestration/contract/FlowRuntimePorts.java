package com.zwbd.agentnexus.sdui.orchestration.contract;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** Runtime capabilities required by orchestration, implemented by the v2 transport adapters. */
public final class FlowRuntimePorts {

    private FlowRuntimePorts() {
    }

    public interface DeviceCommands {
        boolean isOnline(String deviceId);

        CompletableFuture<CommandResult> showSection(
                String deviceId, Map<String, Object> section, String sceneId);

        CompletableFuture<CommandResult> requestAction(
                String deviceId, String action, Map<String, Object> parameters);

        CompletableFuture<CommandResult> startAudio(
                String deviceId, int sampleRate, int channels, int bitsPerSample);

        boolean sendAudio(String deviceId, byte[] pcm, Object producer);

        CompletableFuture<CommandResult> stopAudio(String deviceId, Object producer);

        void abortAudio(String deviceId, String reason, Object producer);

        CompletableFuture<CommandResult> showImage(String deviceId, Object image, String sceneId);

        CompletableFuture<CommandResult> openCanvas(String deviceId, int width, int height,
                                                    int[] palette, int fps, String sceneId);

        boolean sendCanvasFrame(String deviceId, byte[] frame);

        CompletableFuture<CommandResult> closeCanvas(String deviceId);

        int maxBinaryFrameBytes();

        long requestTimeoutMs();
    }

    public interface ViewState {
        void remember(String deviceId, Map<String, Object> section, String sceneId);
    }

    /** Enqueues delayed runtime work on the device's serialized, tenant-aware execution lane. */
    public interface DeviceWork {
        long advanceGeneration(String deviceId);

        boolean isCurrentGeneration(String deviceId, long generation);

        boolean execute(String deviceId, String task, Runnable action);
    }

    public interface RecordedAudio {
        default void expectCapture(String deviceId, String sessionId) { }

        default void cancelCaptureExpectation(String deviceId, String sessionId) { }

        default void cancelCaptureSession(String deviceId, String sessionId) {
            cancelCaptureExpectation(deviceId, sessionId);
        }

        /** Forget an expired continuation while retaining any already archived artifact. */
        default void abandonCaptureSession(String deviceId, String sessionId) {
            cancelCaptureExpectation(deviceId, sessionId);
        }

        /** Restore an already archived, unconsumed capture by its stable session identity. */
        default boolean restoreArchivedCapture(String deviceId, String sessionId) { return false; }

        default Optional<CapturedAudio> takeCompleted(String deviceId, String sessionId) {
            return takeCompleted(deviceId);
        }

        Optional<CapturedAudio> takeCompleted(String deviceId);
    }

    public record CommandResult(boolean ok, String error) {
    }

    public record AudioPayload(byte[] pcm, int sampleRate, int channels, int bitsPerSample) {
        public boolean isEmpty() {
            return pcm == null || pcm.length == 0;
        }
    }

    public record CapturedAudio(AudioPayload payload, String artifactId) {
    }
}
