package com.zwbd.agentnexus.sdui.orchestration.resource;

import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.resource.device.ResourceImageDisplayService;
import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.v2.audio.AudioOperationControl;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.display.DisplaySessionService;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Business consumption: keeps scene ownership and waits for actual terminal completion. */
@Service
@RequiredArgsConstructor
public class BusinessMaterialPlayer {
    private final BusinessMaterialService materials;
    private final SdCommandService commands;
    private final AudioStreamService audio;
    private final AudioOperationControl audioControl;
    private final DeviceConnectionRegistry connections;
    private final ResourceImageDisplayService images;

    public Map<String, Object> show(String deviceId, ValueArgument.Catalog input, String sceneId) {
        materials.assertReady(deviceId, input);
        if (!com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec.isImage(input.frozen().get("type"))) throw new IllegalArgumentException("请选择图片素材");
        try {
            var outcome = images.show(deviceId, new DisplaySessionService.ResourceImageSnapshot(
                    String.valueOf(input.frozen().get("sha256")), ((Number) input.frozen().get("size")).longValue()),
                    sceneId).get(11, TimeUnit.SECONDS);
            if (!outcome.ok()) throw new IllegalArgumentException(outcome.error());
            return Map.of("source", "catalog", "resourceId", input.resourceId(), "sha256", input.frozen().get("sha256"));
        } catch (Exception error) {
            throw failure(error);
        }
    }

    public Map<String, Object> play(String deviceId, ValueArgument.Catalog input) {
        long generation = connections.currentGeneration(deviceId);
        materials.assertReady(deviceId, input);
        if (!"pcm_s16le".equals(input.frozen().get("type"))) throw new IllegalArgumentException("请选择音频素材");
        String hash = String.valueOf(input.frozen().get("sha256"));
        // SDR1 PCM is 22050 Hz, mono, 16 bit. Include the header and a completion margin.
        long timeoutMs = ((Number) input.frozen().get("size")).longValue() * 1000 / 44100 + 15_000;
        var previousPlayback = audio.playbackCheckpoint(deviceId);
        String owner = audio.reserveResourcePlayback(deviceId)
                .orElseThrow(() -> new IllegalArgumentException("音频设备正忙，请稍后重试"));
        audioControl.interrupt(deviceId);
        Object version = audioControl.version(deviceId);
        boolean terminalFinished = false;
        try {
            var accepted = commands.executeAccepted(deviceId, V2Names.AUDIO_RESOURCE_PLAY, Map.of("sha256", hash),
                    V2Names.AUDIO_RESOURCE_STATE_EVENT, hash, timeoutMs, generation).get(11, TimeUnit.SECONDS);
            if (!accepted.accepted()) {
                terminalFinished = !ProtocolErrors.TIMEOUT.equals(accepted.error());
                if (terminalFinished) audio.restoreRejectedResourceStart(deviceId, owner, previousPlayback);
                if (!terminalFinished && audio.bindResourcePlayback(deviceId, owner, accepted.requestId())) {
                    owner = accepted.requestId();
                }
                throw new IllegalArgumentException(accepted.error());
            }
            if (!audio.bindResourcePlayback(deviceId, owner, accepted.requestId())) {
                throw new IllegalArgumentException("音频播放已被中断");
            }
            owner = accepted.requestId();
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            JsonNode event = null;
            while (event == null) {
                if (!connections.isCurrent(deviceId, generation) || !audioControl.current(deviceId, version)) {
                    throw new IllegalArgumentException("素材播放被中断或设备连接已变化");
                }
                if (System.nanoTime() >= deadline) throw new IllegalArgumentException("素材播放完成状态未确认");
                try { event = accepted.stateEvent().get(100, TimeUnit.MILLISECONDS); }
                catch (TimeoutException waiting) { /* Also check cancellation while the terminal plays. */ }
            }
            terminalFinished = java.util.List.of("complete", "stopped", "failed").contains(event.path("state").asText());
            requireState(new SdCommandService.CommandOutcome(accepted.requestId(), generation, true, null, event), "complete");
            return detail(input, accepted.requestId());
        } catch (Exception error) {
            throw failure(error);
        } finally {
            if (!terminalFinished && audioControl.current(deviceId, version)
                    && connections.isCurrent(deviceId, generation) && audio.ownsResourcePlayback(deviceId, owner)) {
                try {
                    var stopped = commands.execute(deviceId, V2Names.AUDIO_RESOURCE_STOP, null,
                            V2Names.AUDIO_RESOURCE_STATE_EVENT, null, 5_000, generation).get(6, TimeUnit.SECONDS);
                    terminalFinished = stopped.completed() && "stopped".equals(stopped.event().path("state").asText());
                } catch (Exception ignored) { /* Keep admission reserved when physical stop is unknown. */ }
            }
            if (terminalFinished || !audioControl.current(deviceId, version)
                    || !connections.isCurrent(deviceId, generation) || !audio.ownsResourcePlayback(deviceId, owner)) {
                audio.releaseResourcePlayback(deviceId, owner);
            }
        }
    }

    private static void requireState(SdCommandService.CommandOutcome result, String expected) {
        if (!result.completed() || !expected.equals(result.event().path("state").asText())
                || !result.requestId().equals(result.event().path("origin_request_id").asText())) {
            String reason = result.error() != null ? result.error() : result.event() == null ? "素材执行状态未确认"
                    : result.event().path("error").asText("素材执行失败：" + result.event().path("state").asText());
            throw new IllegalArgumentException(reason);
        }
    }

    private static Map<String, Object> detail(ValueArgument.Catalog input, String requestId) {
        return Map.of("source", "catalog", "resourceId", input.resourceId(), "sha256", input.frozen().get("sha256"),
                "requestId", requestId);
    }

    private static IllegalArgumentException failure(Exception error) {
        if (error instanceof InterruptedException) Thread.currentThread().interrupt();
        Throwable cause = error.getCause() == null ? error : error.getCause();
        return new IllegalArgumentException(cause.getMessage() == null ? "素材执行状态未确认" : cause.getMessage(), cause);
    }
}
