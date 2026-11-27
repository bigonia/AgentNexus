package com.zwbd.agentnexus.sdui.resource.device;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService.DeviceResourcesView;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncJobService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncJobService.JobView;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import com.zwbd.agentnexus.sdui.v2.debug.PlatformRequestDispatcher;
import com.zwbd.agentnexus.sdui.v2.display.DisplaySessionService;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.List;

@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class ResourceConsumptionService {
    private final DeviceResourceService resources;
    private final SdCommandService commands;
    private final DeviceTenantScope tenantScope;
    private final ResourceSyncJobService jobs;
    private final DeviceConnectionRegistry connections;
    private final AudioStreamService audioStreams;
    private final com.zwbd.agentnexus.sdui.v2.audio.AudioOperationControl audioControl;
    private final PlatformRequestDispatcher debug;
    private final TerminalSceneService scenes;
    private final DisplaySessionService displays;
    private final DeviceSender sender;
    private final com.zwbd.agentnexus.sdui.v2.display.NetworkImageService networkImages;
    private final com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver sections;
    private final Map<String, PlaybackSnapshot> playbacks = new ConcurrentHashMap<>();
    private final java.util.Set<String> statusQueries = ConcurrentHashMap.newKeySet();

    public CompletableFuture<ConsumptionResult> show(String deviceId, String sha256, Long timeoutMs) {
        resources.assertOwnedDevice(deviceId);
        return CompletableFuture.completedFuture(debug.onDevice(deviceId,
                () -> showOnDevice(deviceId, sha256, timeoutMs).join()));
    }

    private CompletableFuture<ConsumptionResult> showOnDevice(String deviceId, String sha256, Long timeoutMs) {
        DeviceResourceService.ObservedResourceView target = target(deviceId, sha256, "image");
        scenes.prepareDebugView(deviceId);
        sender.pauseCanvasForClose(deviceId);
        CompletableFuture<SdCommandService.CommandOutcome> pending;
        try {
            pending = commands.execute(deviceId, V2Names.DISPLAY_RESOURCE_SHOW,
                    java.util.Map.of("sha256", target.sha256()), V2Names.DISPLAY_RESOURCE_STATE_EVENT,
                    target.sha256(), timeout(timeoutMs));
        } catch (RuntimeException error) {
            sender.resumeCanvasAfterFailedClose(deviceId);
            throw error;
        }
        return pending.whenComplete((outcome, error) -> {
                    if (error != null) {
                        log.warn("SD image display failed: device={}, sha256={}, stage=command", deviceId, target.sha256(), error);
                    } else if (outcome != null) {
                        log.info("SD image display result: device={}, sha256={}, requestId={}, connectionGeneration={}, accepted={}, completed={}, error={}, state={}, eventError={}",
                                deviceId, target.sha256(), outcome.requestId(), outcome.connectionGeneration(),
                                outcome.resultOk(), outcome.completed(), outcome.error(), text(outcome.event(), "state"), text(outcome.event(), "error"));
                    }
                    if (error == null && outcome != null && outcome.completed()
                            && connections.isCurrent(deviceId, outcome.connectionGeneration())
                            && "displayed".equals(text(outcome.event(), "state"))
                            && outcome.requestId().equals(text(outcome.event(), "origin_request_id"))
                            && "sd_resource".equals(text(outcome.event(), "source"))) {
                        synchronized (displays.snapshot(deviceId)) {
                            networkImages.invalidate(deviceId);
                            displays.rememberResourceImage(deviceId,
                                    new DisplaySessionService.ResourceImageSnapshot(target.sha256(), target.size()));
                            tenantScope.runWith(deviceId, () -> sections.forget(deviceId));
                            sender.clearCanvasState(deviceId);
                        }
                        scenes.debugUiAccepted(deviceId);
                    } else {
                        sender.resumeCanvasAfterFailedClose(deviceId);
                    }
                })
                .thenCompose(outcome -> {
                    String terminalState = text(outcome.event(), "state");
                    if ("displayed".equals(terminalState)
                            && outcome.requestId().equals(text(outcome.event(), "origin_request_id"))
                            && "sd_resource".equals(text(outcome.event(), "source"))) {
                        return CompletableFuture.completedFuture(result(outcome.requestId(), outcome.connectionGeneration(),
                                outcome.completed(), outcome.error(), outcome.event()));
                    }
                    if (!"failed".equals(terminalState)) {
                        return CompletableFuture.completedFuture(new ConsumptionResult(outcome.requestId(),
                                outcome.connectionGeneration(), outcome.resultOk(), false, "unknown",
                                outcome.error() == null ? "display_state_unconfirmed" : outcome.error(),
                                outcome.event(), null));
                    }
                    String failure = outcome.error() == null ? text(outcome.event(), "error") : outcome.error();
                    return commands.execute(deviceId, V2Names.DISPLAY_RESOURCE_STATUS, null,
                                    V2Names.DISPLAY_RESOURCE_STATE_EVENT, null, timeout(timeoutMs))
                            .thenApply(current -> new ConsumptionResult(outcome.requestId(),
                                    outcome.connectionGeneration(), outcome.resultOk(), current.completed(),
                                    "failed", failure, current.event(), null));
                });
    }

    public CompletableFuture<ConsumptionResult> displayStatus(String deviceId, Long timeoutMs) {
        resources.assertOwnedDevice(deviceId);
        return commands.execute(deviceId, V2Names.DISPLAY_RESOURCE_STATUS, null,
                        V2Names.DISPLAY_RESOURCE_STATE_EVENT, null, timeout(timeoutMs))
                .thenApply(outcome -> result(outcome.requestId(), outcome.connectionGeneration(), outcome.completed(),
                        outcome.error(), outcome.event()));
    }

    public CompletableFuture<ConsumptionResult> play(String deviceId, String sha256, Long timeoutMs) {
        resources.assertOwnedDevice(deviceId);
        if (audioStreams.directionOf(deviceId) == AudioStreamService.Direction.UPLINK) throw new IllegalStateException("busy");
        long generation = connections.currentGeneration(deviceId);
        DeviceResourceService.ObservedResourceView target = target(deviceId, sha256, "pcm_s16le");
        debug.signalAudioReplacement(deviceId);
        return CompletableFuture.completedFuture(debug.onDevice(deviceId, () -> {
            var stopped = debug.replaceAudio(deviceId);
            if (!stopped.ok()) throw new IllegalStateException(stopped.error());
            return playOnDevice(deviceId, target, timeoutMs, generation).join();
        }));
    }

    /** Agent callers already hold device admission; playback replaces network/SD sources but not capture. */
    public CompletableFuture<ConsumptionResult> playAdmitted(String deviceId, String sha256, Long timeoutMs) {
        long generation = connections.currentGeneration(deviceId);
        var target = target(deviceId, sha256, "pcm_s16le");
        return playOnDevice(deviceId, target, timeoutMs, generation);
    }

    public CompletableFuture<ConsumptionResult> stopAdmitted(String deviceId, String requestId, long generation, Long timeoutMs) {
        resources.assertOwnedDevice(deviceId);
        if (!connections.isCurrent(deviceId, generation) || !audioStreams.ownsResourcePlayback(deviceId, requestId)) {
            throw new IllegalArgumentException("播放已结束、被替换或设备连接已变化");
        }
        String stopOwner = audioStreams.claimResourceStop(deviceId, requestId)
                .orElseThrow(() -> new IllegalArgumentException("播放已被替换，不能停止其他音频"));
        try {
            return stopOnDevice(deviceId, timeoutMs, generation, requestId).whenComplete((result, error) -> {
                if (error == null && result.confirmed() && "stopped".equals(result.state()))
                    audioStreams.releaseResourcePlayback(deviceId, stopOwner);
                else audioStreams.restoreResourcePlayback(deviceId, stopOwner, requestId);
            });
        } catch (RuntimeException error) {
            audioStreams.restoreResourcePlayback(deviceId, stopOwner, requestId);
            throw error;
        }
    }

    private CompletableFuture<ConsumptionResult> playOnDevice(String deviceId,
            DeviceResourceService.ObservedResourceView target, Long timeoutMs, long generation) {
        var previousPlayback = audioStreams.playbackCheckpoint(deviceId);
        String reservation = audioStreams.reserveResourcePlayback(deviceId)
                .orElseThrow(() -> new IllegalStateException("audio_busy"));
        audioControl.interrupt(deviceId);
        CompletableFuture<SdCommandService.AcceptedCommand> command;
        try {
            command = commands.executeAccepted(deviceId, V2Names.AUDIO_RESOURCE_PLAY,
                        java.util.Map.of("sha256", target.sha256()), V2Names.AUDIO_RESOURCE_STATE_EVENT,
                        target.sha256(), timeoutMs == null ? 30_000 : Math.max(1000, Math.min(300_000, timeoutMs)), generation);
        } catch (RuntimeException error) {
            audioStreams.restoreRejectedResourceStart(deviceId, reservation, previousPlayback);
            throw error;
        }
        return command.handle((accepted, error) -> {
            if (error != null || accepted == null) {
                if (!connections.isCurrent(deviceId, generation)) audioStreams.releaseResourcePlayback(deviceId, reservation);
                return new ConsumptionResult(reservation, generation, false, false, "unknown",
                        error == null ? "audio_acceptance_unknown" : message(error), null, null);
            }
            boolean unknown = !accepted.accepted() && "timeout".equals(accepted.error());
            if (!accepted.accepted() && !unknown) {
                audioStreams.restoreRejectedResourceStart(deviceId, reservation, previousPlayback);
                return new ConsumptionResult(accepted.requestId(), accepted.connectionGeneration(), false, false,
                        "failed", accepted.error(), null, null);
            }
            if (!audioStreams.bindResourcePlayback(deviceId, reservation, accepted.requestId())) {
                // Keep the terminal operation conservative: a successful acceptance without an admission token
                // must not permit a second audio operation to start concurrently.
                return new ConsumptionResult(accepted.requestId(), accepted.connectionGeneration(), true,
                        false, "unknown", "audio_admission_lost", null, null);
            }
            JobView job = tenantScope.callWith(deviceId, () -> jobs.createPlayback(deviceId, target.sha256(),
                    target.size(), accepted.connectionGeneration(), target.resourceId(), accepted.requestId()));
            PlaybackSnapshot snapshot = new PlaybackSnapshot(accepted.requestId(), target.sha256(),
                    unknown ? "unknown" : "accepted", accepted.error(), job.jobId());
            playbacks.put(deviceId, snapshot);
            accepted.stateEvent().whenComplete((event, eventError) -> {
                tenantScope.runWith(deviceId, () -> recordPlaybackEvent(deviceId, accepted.requestId(), job.jobId(),
                        event, eventError));
            });
            return new ConsumptionResult(accepted.requestId(), accepted.connectionGeneration(), accepted.accepted(),
                    false, unknown ? "unknown" : "accepted", accepted.error(), null, job.jobId());
        });
    }

    public CompletableFuture<ConsumptionResult> stop(String deviceId, Long timeoutMs) {
        resources.assertOwnedDevice(deviceId);
        return CompletableFuture.completedFuture(debug.onDevice(deviceId,
                () -> stopOnDevice(deviceId, timeoutMs).join()));
    }

    private CompletableFuture<ConsumptionResult> stopOnDevice(String deviceId, Long timeoutMs) {
        return stopOnDevice(deviceId, timeoutMs, connections.currentGeneration(deviceId));
    }

    private CompletableFuture<ConsumptionResult> stopOnDevice(String deviceId, Long timeoutMs, long generation) {
        return stopOnDevice(deviceId, timeoutMs, generation, audioStreams.resourcePlaybackOwner(deviceId).orElse(null));
    }

    private CompletableFuture<ConsumptionResult> stopOnDevice(String deviceId, Long timeoutMs, long generation,
                                                                String expectedOrigin) {
        String previousOwner = audioStreams.resourcePlaybackOwner(deviceId).orElse(null);
        return commands.execute(deviceId, V2Names.AUDIO_RESOURCE_STOP, null,
                        V2Names.AUDIO_RESOURCE_STATE_EVENT, null, timeout(timeoutMs), generation)
                .thenApply(outcome -> {
                    ConsumptionResult result = result(outcome.requestId(), outcome.connectionGeneration(), outcome.completed(),
                            outcome.error(), outcome.event());
                    if (!result.confirmed() || !"stopped".equals(result.state())) return result;
                    String origin = text(outcome.event(), "origin_request_id");
                    if (expectedOrigin != null && !expectedOrigin.equals(origin)) {
                        return new ConsumptionResult(outcome.requestId(), outcome.connectionGeneration(), outcome.resultOk(),
                                false, "unknown", "origin_request_id_mismatch", outcome.event(), null);
                    }
                    if (!connections.isCurrent(deviceId, outcome.connectionGeneration())) return result;
                    audioStreams.releaseResourcePlayback(deviceId, previousOwner);
                    PlaybackSnapshot current = playbacks.get(deviceId);
                    if (current != null && current.requestId().equals(origin)) {
                        playbacks.replace(deviceId, current, new PlaybackSnapshot(current.requestId(), current.sha256(),
                                "stopped", null, current.jobId()));
                        audioStreams.releaseResourcePlayback(deviceId, origin);
                    }
                    if (origin != null) tenantScope.runWith(deviceId, () ->
                            jobs.findPlaybackByRequest(deviceId, origin).ifPresent(job ->
                                    jobs.finishPlayback(job.jobId(), "cancelled", "stopped", "stopped_by_user")));
                    return result;
                });
    }

    public CompletableFuture<ConsumptionResult> audioStatus(String deviceId, Long timeoutMs) {
        resources.assertOwnedDevice(deviceId);
        String previousOwner = audioStreams.resourcePlaybackOwner(deviceId).orElse(null);
        return commands.execute(deviceId, V2Names.AUDIO_RESOURCE_STATUS, null,
                        V2Names.AUDIO_RESOURCE_STATE_EVENT, null, timeout(timeoutMs))
                .thenApply(outcome -> {
                    ConsumptionResult status = result(outcome.requestId(), outcome.connectionGeneration(), outcome.completed(),
                            outcome.error(), outcome.event());
                    PlaybackSnapshot current = playbacks.get(deviceId);
                    if (!connections.isCurrent(deviceId, outcome.connectionGeneration())
                            || !java.util.Objects.equals(previousOwner, audioStreams.resourcePlaybackOwner(deviceId).orElse(null)))
                        return status;
                    if (status.confirmed() && "idle".equals(status.state())
                            && connections.isCurrent(deviceId, outcome.connectionGeneration())) {
                        audioStreams.releaseResourcePlayback(deviceId, previousOwner);
                    }
                    String origin = text(outcome.event(), "origin_request_id");
                    if (status.confirmed() && origin != null) {
                        if (current != null && !current.requestId().equals(origin)) {
                        playbacks.replace(deviceId, current, new PlaybackSnapshot(current.requestId(), current.sha256(),
                                "superseded", "playback_replaced", current.jobId()));
                            audioStreams.releaseResourcePlayback(deviceId, current.requestId());
                        }
                        tenantScope.runWith(deviceId, () -> {
                            if (!java.util.Objects.equals(previousOwner, audioStreams.resourcePlaybackOwner(deviceId).orElse(null))) return;
                            JobView operation = jobs.findPlaybackByRequest(deviceId, origin).orElse(null);
                            if (operation != null) {
                                recordPlaybackEvent(deviceId, origin, operation.jobId(), outcome.event(), null);
                            }
                            if (previousOwner != null && !origin.equals(previousOwner)) {
                                jobs.findPlaybackByRequest(deviceId, previousOwner).ifPresent(previous ->
                                        jobs.finishPlayback(previous.jobId(), "cancelled", "superseded", "playback_replaced"));
                            }
                        });
                        if (status.state() != null && List.of("complete", "stopped", "failed").contains(status.state())) {
                            audioStreams.releaseResourcePlayback(deviceId, origin);
                        }
                    }
                    return status;
                });
    }

    private DeviceResourceService.ObservedResourceView target(String deviceId, String sha256, String type) {
        resources.assertOwnedDevice(deviceId);
        return tenantScope.callWith(deviceId, () -> {
            DeviceResourcesView snapshot = resources.snapshot(deviceId);
            if (!snapshot.snapshotValid()) throw new IllegalStateException("device resource snapshot is unavailable");
            DeviceResourceService.ObservedResourceView item = snapshot.items().stream()
                    .filter(row -> row.sha256().equals(sha256) && row.recognized())
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("resource is not recognized by the platform"));
            if (!("image".equals(type) ? com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec.isImage(item.type()) : type.equals(item.type()))) throw new IllegalArgumentException("resource type cannot be consumed by this operation");
            if (item.metadataMismatch()) throw new IllegalStateException("terminal resource metadata does not match platform content");
            return item;
        });
    }

    private static long timeout(Long value) { return value == null ? 30_000 : Math.max(1_000, Math.min(120_000, value)); }

    private static ConsumptionResult result(String requestId, long generation, boolean complete, String error,
                                            JsonNode event) {
        return new ConsumptionResult(requestId, generation, complete, complete && event != null,
                text(event, "state"), error == null && complete && event != null ? text(event, "error") : error, event, null);
    }

    private static String text(JsonNode node, String field) {
        return node != null && node.path(field).isTextual() ? node.path(field).asText() : null;
    }

    private static String message(Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) cause = cause.getCause();
        return cause.getMessage() == null ? "audio_state_unknown" : cause.getMessage();
    }

    public PlaybackSnapshot playbackSnapshot(String deviceId, String requestId) {
        resources.assertOwnedDevice(deviceId);
        return tenantScope.callWith(deviceId, () -> {
            resources.snapshot(deviceId); // Enforce ownership even when no playback is currently tracked.
            JobView job = jobs.findPlaybackByRequest(deviceId, requestId).orElse(null);
            if (job == null) return new PlaybackSnapshot(requestId, null, "unknown", "operation_not_found", null);
            return new PlaybackSnapshot(requestId, job.sha256(),
                    String.valueOf(job.params().getOrDefault("playbackState", job.state())),
                    (String) job.params().getOrDefault("playbackError", job.error()), job.jobId());
        });
    }

    @EventListener
    public void onRuntimeReady(DeviceRuntimeReadyEvent event) {
        tenantScope.runWith(event.deviceId(), () -> {
            jobs.recoverPlaybacksForDevice(event.deviceId());
            jobs.latestActivePlayback(event.deviceId()).ifPresent(job -> {
                Object requestId = job.params().get("originRequestId");
                if (requestId instanceof String id && !audioStreams.hasResourcePlayback(event.deviceId())) {
                    audioStreams.reserveResourcePlaybackIfIdle(event.deviceId())
                            .ifPresent(reservation -> audioStreams.bindResourcePlayback(event.deviceId(), reservation, id));
                }
            });
        });
        // The terminal retains only its current/latest audio snapshot; a query after reconnect recovers it.
        tenantScope.callWith(event.deviceId(), () -> audioStatus(event.deviceId(), 10_000L))
                .whenComplete((result, error) -> tenantScope.runWith(event.deviceId(), () -> {
            if (error != null || result == null || !result.confirmed() || result.event() == null) return;
            String origin = text(result.event(), "origin_request_id");
            if (origin == null) return;
            JobView job = jobs.findPlaybackByRequest(event.deviceId(), origin).orElse(null);
            if (job != null) recordPlaybackEvent(event.deviceId(), origin, job.jobId(), result.event(), null);
            else jobs.latestActivePlayback(event.deviceId()).ifPresent(active ->
                    jobs.finishPlayback(active.jobId(), "cancelled", "superseded", "playback_replaced"));
        }));
    }

    @Scheduled(fixedDelayString = "${sdui.resources.audio-status-poll-ms:5000}")
    public void pollActivePlaybacks() {
        for (String deviceId : connections.onlineDeviceIds()) {
            if (!statusQueries.add(deviceId)) continue;
            JobView active;
            try {
                active = tenantScope.callWith(deviceId, () -> jobs.latestActivePlayback(deviceId).orElse(null));
            } catch (RuntimeException error) {
                statusQueries.remove(deviceId);
                continue;
            }
            if (active == null) {
                statusQueries.remove(deviceId);
                continue;
            }
            tenantScope.callWith(deviceId, () -> audioStatus(deviceId, 10_000L))
                    .whenComplete((ignored, error) -> statusQueries.remove(deviceId));
        }
    }

    private void recordPlaybackEvent(String deviceId, String requestId, String jobId,
                                     JsonNode event, Throwable error) {
        PlaybackSnapshot current = playbacks.get(deviceId);
        if (error != null) {
            String reason = message(error);
            jobs.finishPlayback(jobId, "paused", "unknown", reason);
            if (current != null && requestId.equals(current.requestId())) {
                playbacks.replace(deviceId, current, new PlaybackSnapshot(requestId, current.sha256(), "unknown", reason, jobId));
            }
            return;
        }
        if (!requestId.equals(text(event, "origin_request_id"))) {
            jobs.finishPlayback(jobId, "paused", "unknown", "origin_request_id_mismatch");
            if (current != null && requestId.equals(current.requestId())) {
                playbacks.replace(deviceId, current, new PlaybackSnapshot(requestId, current.sha256(),
                        "unknown", "origin_request_id_mismatch", jobId));
            }
            return;
        }
        String terminalState = text(event, "state");
        String jobState = switch (terminalState == null ? "" : terminalState) {
            case "complete" -> "succeeded";
            case "stopped" -> "cancelled";
            case "failed" -> "failed";
            case "starting", "playing" -> "running";
            default -> "paused";
        };
        String terminalError = text(event, "error");
        jobs.finishPlayback(jobId, jobState, terminalState == null ? "unknown" : terminalState, terminalError);
        if (terminalState != null && List.of("complete", "stopped", "failed").contains(terminalState)) {
            audioStreams.releaseResourcePlayback(deviceId, requestId);
        }
        if (current != null && requestId.equals(current.requestId())) {
            playbacks.replace(deviceId, current, new PlaybackSnapshot(requestId, current.sha256(),
                    terminalState == null ? "unknown" : terminalState, terminalError, jobId));
        }
    }

    public record PlaybackSnapshot(String requestId, String sha256, String state, String error, String jobId) {}

    public record ConsumptionResult(String requestId, long connectionGeneration, boolean accepted,
                                    boolean confirmed, String state, String error, JsonNode event, String jobId) {}
}
