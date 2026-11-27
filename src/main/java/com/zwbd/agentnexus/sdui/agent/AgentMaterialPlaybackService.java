package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.resource.device.ResourceConsumptionService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncService;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/** Account-shared playback, called after device ownership admission on the device command lane. */
@Service
@RequiredArgsConstructor
public class AgentMaterialPlaybackService {
    private final ResourceConsumptionService consumption;
    private final ResourceSyncService jobs;
    private final AudioStreamService audio;
    private final DeviceConnectionRegistry connections;
    private final Map<String, Playback> playbacks = new ConcurrentHashMap<>();
    private record Playback(String owner, String client, String session, String playbackId, String sha256, long generation,
                            java.util.concurrent.CompletableFuture<ResourceConsumptionService.ConsumptionResult> result) { }

    public ResourceConsumptionService.ConsumptionResult start(String deviceId, String sha256, long size, String client, String session) {
        long generation = connections.currentGeneration(deviceId);
        String playbackId = java.util.UUID.randomUUID().toString();
        var pending = consumption.playAdmitted(deviceId, sha256, size * 1000 / 44100 + 15_000);
        playbacks.put(deviceId, new Playback(com.zwbd.agentnexus.common.web.GlobalContext.getUserId(), client, session, playbackId, sha256, generation, pending));
        try {
            var result = pending.get(12, TimeUnit.SECONDS);
            return new ResourceConsumptionService.ConsumptionResult(playbackId, result.connectionGeneration(), result.accepted(),
                    result.confirmed(), result.state(), result.error(), result.event(), result.jobId());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return unknown(playbackId, generation, "interrupted");
        } catch (Exception e) { return unknown(playbackId, generation, "audio_acceptance_unknown"); }
    }

    private static ResourceConsumptionService.ConsumptionResult unknown(String playbackId, long generation, String reason) {
        return new ResourceConsumptionService.ConsumptionResult(playbackId, generation, false, false, "unknown", reason, null, null);
    }

    public Map<String, Object> status(String deviceId, String requestId, String client, String session) {
        var playback = require(deviceId, requestId, client, session);
        var result = new LinkedHashMap<String, Object>();
        result.put("playbackId", playback.playbackId());
        result.put("connectionCurrent", connections.isCurrent(deviceId, playback.generation()));
        ResourceConsumptionService.ConsumptionResult played = playback.result().isCompletedExceptionally()
                ? null : playback.result().getNow(null);
        if (played != null && connections.isCurrent(deviceId, playback.generation())
                && audio.ownsResourcePlayback(deviceId, played.requestId())) {
            try {
                var observed = consumption.audioStatus(deviceId, 5_000L).get(6, TimeUnit.SECONDS);
                result.put("statusConfirmed", observed.confirmed());
                if (observed.state() != null) result.put("terminalState", observed.state());
                if (!observed.confirmed()) result.put("statusError", observed.error() == null ? "status_unconfirmed" : observed.error());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                result.put("statusConfirmed", false);
                result.put("statusError", "interrupted");
            } catch (Exception e) {
                result.put("statusConfirmed", false);
                result.put("statusError", "status_unconfirmed");
            }
        }
        result.put("ownsAudio", played != null && audio.ownsResourcePlayback(deviceId, played.requestId()));
        if (played != null && played.jobId() != null) {
            var job = jobs.findJob(deviceId, played.jobId()).orElseThrow(() -> new IllegalArgumentException("播放记录不存在"));
            result.put("state", job.state());
            result.put("phase", job.phase());
            result.put("error", job.error());
        } else {
            result.put("state", played == null ? "unknown" : played.state());
            result.put("phase", "unknown");
            result.put("error", played == null ? "audio_acceptance_unknown" : played.error());
        }
        return result;
    }

    public ResourceConsumptionService.ConsumptionResult stop(String deviceId, String requestId, String client, String session) {
        var playback = require(deviceId, requestId, client, session);
        try {
            if (!playback.result().isDone() || playback.result().isCompletedExceptionally())
                throw new IllegalArgumentException("播放开始尚未确认，请等待后查询");
            var played = playback.result().getNow(null);
            return consumption.stopAdmitted(deviceId, played.requestId(), playback.generation(), 5_000L).get(6, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("停止状态未确认，保留音频占用保护", e);
        } catch (Exception e) { throw new IllegalArgumentException("停止状态未确认或播放已被替换", e); }
    }

    public record Binding(String requestId, long generation) { }
    public Binding binding(String device, String playbackId, String client, String session) {
        var playback=require(device,playbackId,client,session);
        var result=playback.result().getNow(null);
        if (result==null || !result.accepted()) throw new IllegalStateException("播放受理状态未确认，不能关联灯光");
        return new Binding(result.requestId(),playback.generation());
    }

    public boolean isPlayingMaterial(String deviceId, String sha256, String client, String session) {
        if (!audio.hasResourcePlayback(deviceId)) return false;
        var playback=playbacks.get(deviceId);
        if (playback==null || !Objects.equals(playback.owner(), com.zwbd.agentnexus.common.web.GlobalContext.getUserId()))
            throw new com.zwbd.agentnexus.sdui.scene.TerminalSceneService.SceneFailure("device_in_use","当前音频不属于当前账号或缺少播放记录");
        if (!connections.isCurrent(deviceId,playback.generation()))
            throw new com.zwbd.agentnexus.sdui.scene.TerminalSceneService.SceneFailure("playback_unknown","播放连接已变化");
        try {
            var observed=consumption.audioStatus(deviceId,5000L).get(6,TimeUnit.SECONDS);
            if (!observed.confirmed() || observed.state()==null) throw new IllegalStateException("播放状态未确认，不执行切换");
            if (java.util.Set.of("idle","complete","stopped","failed").contains(observed.state())) return false;
            var played=playback.result().getNow(null);
            String origin=observed.event()==null?"":observed.event().path("origin_request_id").asText();
            if (played==null || !played.requestId().equals(origin)) throw new IllegalStateException("播放归属未确认，不执行切换");
            if (!java.util.Set.of("playing","starting").contains(observed.state())) throw new IllegalStateException("播放状态未确认，不执行切换");
            return playback.sha256().equals(sha256);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("播放查询被中断，状态未确认",e);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("播放状态未确认，不执行切换",e);
        }
    }

    public ResourceConsumptionService.ConsumptionResult stopCurrent(String deviceId, String client, String session) {
        if (audio.hasActiveStream(deviceId)) throw new IllegalStateException("audio_stream_busy");
        if (!audio.hasResourcePlayback(deviceId))
            return new ResourceConsumptionService.ConsumptionResult("", connections.currentGeneration(deviceId), true, true, "idle", null, null, null);
        var playback=playbacks.get(deviceId);
        if (playback==null || !Objects.equals(playback.owner(), com.zwbd.agentnexus.common.web.GlobalContext.getUserId()))
            throw new com.zwbd.agentnexus.sdui.scene.TerminalSceneService.SceneFailure("device_in_use", "当前音频不属于当前账号或缺少播放记录");
        return stop(deviceId,playback.playbackId(),client,session);
    }

    private Playback require(String deviceId, String requestId, String client, String session) {
        Playback playback = playbacks.get(deviceId);
        if (playback == null || !Objects.equals(playback.playbackId(), requestId)
                || !Objects.equals(playback.owner(), com.zwbd.agentnexus.common.web.GlobalContext.getUserId())) {
            throw new IllegalArgumentException("播放不属于当前账号或已被后续播放替换");
        }
        return playback;
    }
}
