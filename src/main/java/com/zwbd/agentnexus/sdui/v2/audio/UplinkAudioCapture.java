package com.zwbd.agentnexus.sdui.v2.audio;

import com.zwbd.agentnexus.sdui.artifact.contract.ArtifactStore;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.transport.sink.AudioUplinkConsumer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * v2 上行录音的业务接缝。
 *
 * <p>协议层只识别音频生命周期；这里把同一段 PCM 聚合成一次可消费的产物，并在流结束时落一份
 * artifact。运行时随后按本次环节声明的 {@code produces.audio} 把它注入值作用域，而不是让
 * 旧录音会话或全局“最近录音”参与新业务模型。</p>
 */
@Slf4j
@Service
public class UplinkAudioCapture implements AudioUplinkConsumer, AudioStreamLifecycleListener {

    private static final int SAMPLE_RATE = 22050;
    private static final int CHANNELS = 1;
    private static final int BITS_PER_SAMPLE = 16;

    private final ArtifactStore artifacts;
    private final DeviceTenantScope deviceTenant;
    private record CaptureKey(String deviceId, String sessionId) { }
    private static final class CaptureSession {
        private final String sessionId;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        private final java.util.concurrent.locks.ReentrantLock lifecycle =
                new java.util.concurrent.locks.ReentrantLock();
        private volatile boolean cancelled;
        private volatile boolean ending;
        private boolean consumed;
        private String artifactId;
        private CapturedAudio captured;

        private CaptureSession(String sessionId) {
            this.sessionId = sessionId;
        }
    }

    private final Map<String, CaptureSession> expectedSessionByDevice = new ConcurrentHashMap<>();
    private final Map<String, CaptureSession> active = new ConcurrentHashMap<>();
    private final Map<CaptureKey, CaptureSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, CapturedAudio> completed = new ConcurrentHashMap<>();
    private final Map<CaptureKey, CapturedAudio> completedBySession = new ConcurrentHashMap<>();

    public UplinkAudioCapture(ArtifactStore artifacts, DeviceTenantScope deviceTenant) {
        this.artifacts = artifacts;
        this.deviceTenant = deviceTenant;
    }

    /** Rehydrates an archived PCM resource after the in-memory stream registry was lost on restart. */
    public boolean restoreArchivedCapture(String deviceId, String sessionId) {
        if (deviceId == null || sessionId == null || sessionId.isBlank()) return false;
        ArtifactStore.StoredArtifact artifact = deviceTenant.callWith(deviceId,
                () -> artifacts.findByCaptureSessionId(deviceId, sessionId).orElse(null));
        if (artifact == null || artifact.blob() == null || artifact.blob().length == 0) return false;
        byte[] pcm = artifact.blob();
        int sampleRate = metadataInt(artifact.metadata(), "sampleRate", SAMPLE_RATE);
        int channels = metadataInt(artifact.metadata(), "channels", CHANNELS);
        int bitsPerSample = metadataInt(artifact.metadata(), "bitsPerSample", BITS_PER_SAMPLE);
        int durationMs = metadataInt(artifact.metadata(), "durationMs",
                (int) ((long) pcm.length * 1000 / (sampleRate * channels * bitsPerSample / 8)));
        String endReason = String.valueOf(artifact.metadata().getOrDefault("endReason", "stopped"));
        CapturedAudio restored = new CapturedAudio(
                new WavPcm.Payload(pcm, sampleRate, channels, bitsPerSample, false),
                artifact.artifactId(), durationMs, endReason);
        CaptureKey key = new CaptureKey(deviceId, sessionId);
        CaptureSession session = sessions.computeIfAbsent(key, ignored -> new CaptureSession(sessionId));
        session.lifecycle.lock();
        try {
            if (session.cancelled || session.consumed) return false;
            session.artifactId = artifact.artifactId();
            session.captured = restored;
            completedBySession.put(key, restored);
            return true;
        } finally {
            session.lifecycle.unlock();
        }
    }

    private static int metadataInt(Map<String, Object> metadata, String name, int fallback) {
        Object value = metadata == null ? null : metadata.get(name);
        return value instanceof Number number ? number.intValue() : fallback;
    }

    @Override
    public void onStreamStarted(String deviceId) {
        // A completed recording belongs only to the immediately preceding capture session.
        completed.remove(deviceId);
        CaptureSession session = expectedSessionByDevice.remove(deviceId);
        if (session == null && active.containsKey(deviceId)) {
            log.warn("设备已有活动上行录音，忽略重复开始事件: device={}", deviceId);
            return;
        }
        if (session == null) session = new CaptureSession(null);
        CaptureSession previous = active.put(deviceId, session);
        if (previous != null && previous != session) {
            log.warn("新的上行录音会话覆盖未结束会话，清理旧会话: device={}, oldSession={}, newSession={}",
                    deviceId, previous.sessionId, session.sessionId);
            cancelUnfinished(deviceId, previous);
        }
    }

    @Override
    public void onStreamStarted(String deviceId, String context) {
        // 本地采集按业务上下文归档；不能覆盖 timed 已预登记的 captureId。
        if (context != null && !context.isBlank() && !active.containsKey(deviceId)
                && !expectedSessionByDevice.containsKey(deviceId)) {
            expectCapture(deviceId, context);
        }
        onStreamStarted(deviceId);
    }

    public void expectCapture(String deviceId, String sessionId) {
        if (deviceId == null || sessionId == null || sessionId.isBlank()) return;
        CaptureSession session = new CaptureSession(sessionId);
        CaptureSession previous = expectedSessionByDevice.put(deviceId, session);
        sessions.put(new CaptureKey(deviceId, sessionId), session);
        if (previous != null) cancelCaptureSession(deviceId, previous.sessionId);
    }

    public void cancelCaptureExpectation(String deviceId, String sessionId) {
        cancelCaptureSession(deviceId, sessionId);
    }

    /** Remove only the unconsumed capture and artifact owned by this session. */
    public void cancelCaptureSession(String deviceId, String sessionId) {
        if (deviceId == null || sessionId == null) return;
        CaptureKey key = new CaptureKey(deviceId, sessionId);
        CaptureSession session = sessions.get(key);
        if (session == null) return;
        session.lifecycle.lock();
        try {
            if (session.consumed) return;
            session.cancelled = true;
            expectedSessionByDevice.remove(deviceId, session);
            active.remove(deviceId, session);
            CapturedAudio captured = completedBySession.remove(key);
            completed.computeIfPresent(deviceId, (ignored, latest) ->
                    session.artifactId != null && latest.artifactId().equals(session.artifactId) ? null : latest);
            sessions.remove(key, session);
            String artifactId = session.artifactId != null ? session.artifactId
                    : captured == null ? null : captured.artifactId();
            if (artifactId != null) {
                try {
                    deviceTenant.runWith(deviceId, () -> artifacts.delete(artifactId));
                    log.info("已清理取消业务对应的未消费录音: device={}, artifact={}", deviceId, artifactId);
                } catch (RuntimeException failure) {
                    log.warn("取消业务录音产物清理失败: device={}, artifact={}, error={}",
                            deviceId, artifactId, failure.getMessage());
                }
            }
        } finally {
            session.lifecycle.unlock();
        }
    }

    /** Forget expired in-memory ownership without deleting an artifact that was already archived. */
    public void abandonCaptureSession(String deviceId, String sessionId) {
        if (deviceId == null || sessionId == null) return;
        CaptureKey key = new CaptureKey(deviceId, sessionId);
        CaptureSession session = sessions.get(key);
        if (session == null) return;
        session.lifecycle.lock();
        try {
            session.cancelled = true;
            expectedSessionByDevice.remove(deviceId, session);
            active.remove(deviceId, session);
            CapturedAudio captured = completedBySession.remove(key);
            sessions.remove(key, session);
            String artifactId = session.artifactId != null ? session.artifactId
                    : captured == null ? null : captured.artifactId();
            if (artifactId != null) {
                completed.computeIfPresent(deviceId, (ignored, latest) ->
                        latest.artifactId().equals(artifactId) ? null : latest);
                log.info("录音续接上下文已过期，保留已归档资源: device={}, artifact={}", deviceId, artifactId);
            }
        } finally {
            session.lifecycle.unlock();
        }
    }

    @Override
    public void onAudioChunk(String deviceId, byte[] pcm) {
        if (pcm == null || pcm.length == 0) {
            return;
        }
        CaptureSession capture = active.get(deviceId);
        if (capture == null || capture.cancelled) {
            log.warn("收到没有开始事件的上行 PCM，已丢弃: device={}", deviceId);
            return;
        }
        ByteArrayOutputStream buffer = capture.buffer;
        synchronized (buffer) {
            if (capture.cancelled) return;
            buffer.write(pcm, 0, pcm.length);
        }
    }

    @Override
    public void onStreamEnded(String deviceId, String reason) {
        java.util.concurrent.atomic.AtomicReference<CaptureSession> ending = new java.util.concurrent.atomic.AtomicReference<>();
        active.computeIfPresent(deviceId, (ignored, current) -> {
            current.ending = true;
            ending.set(current);
            return null;
        });
        CaptureSession capture = ending.get();
        if (capture == null) {
            return;
        }
        capture.lifecycle.lock();
        try {
            if (capture.cancelled) return;
            byte[] pcm;
            synchronized (capture.buffer) {
                pcm = capture.buffer.toByteArray();
            }
            if (pcm.length == 0) {
                if (capture.sessionId != null) sessions.remove(new CaptureKey(deviceId, capture.sessionId), capture);
                log.warn("上行录音为空，不生成 artifact: device={}, reason={}", deviceId, reason);
                return;
            }
            int durationMs = (int) ((long) pcm.length * 1000 / (SAMPLE_RATE * CHANNELS * BITS_PER_SAMPLE / 8));
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("sampleRate", SAMPLE_RATE);
            metadata.put("channels", CHANNELS);
            metadata.put("bitsPerSample", BITS_PER_SAMPLE);
            metadata.put("durationMs", durationMs);
            metadata.put("endReason", reason == null ? "stopped" : reason);
            if (capture.sessionId != null) metadata.put("captureSessionId", capture.sessionId);
            deviceTenant.runWith(deviceId, () -> {
                var artifact = artifacts.save(deviceId, "audio/recording", "audio/L16;rate=22050;channels=1", metadata, pcm);
                CapturedAudio captured = new CapturedAudio(
                        new WavPcm.Payload(pcm, SAMPLE_RATE, CHANNELS, BITS_PER_SAMPLE, false),
                        artifact.artifactId(), durationMs, String.valueOf(metadata.get("endReason")));
                capture.artifactId = artifact.artifactId();
                capture.captured = captured;
                completed.put(deviceId, captured);
                if (capture.sessionId != null) {
                    completedBySession.put(new CaptureKey(deviceId, capture.sessionId), captured);
                }
                log.info("v2 上行录音已归档: device={}, artifact={}, bytes={}, durationMs={}",
                        deviceId, artifact.artifactId(), pcm.length, durationMs);
            });
        } finally {
            capture.lifecycle.unlock();
        }
    }

    @Override
    public void onStreamEnded(String deviceId, AudioStreamService.StreamState state) {
        if (state.direction() == AudioStreamService.Direction.UPLINK) {
            onStreamEnded(deviceId, state.endReason());
        }
    }

    @Override
    public void onStreamDiscarded(String deviceId) {
        CaptureSession recording = active.remove(deviceId);
        CaptureSession expected = expectedSessionByDevice.remove(deviceId);
        completed.remove(deviceId);
        cancelUnfinished(deviceId, recording);
        if (expected != recording) cancelUnfinished(deviceId, expected);
        sessions.forEach((key, session) -> {
            if (deviceId.equals(key.deviceId()) && session.ending) {
                cancelCaptureSession(deviceId, key.sessionId());
            }
        });
    }

    private void cancelUnfinished(String deviceId, CaptureSession session) {
        if (session == null) return;
        if (session.sessionId == null) {
            session.lifecycle.lock();
            try { session.cancelled = true; }
            finally { session.lifecycle.unlock(); }
            return;
        }
        cancelCaptureSession(deviceId, session.sessionId);
    }

    /**
     * 取走设备最近完成的一段录音。一次录音只允许注入一次续接，防止后续无关交互复用旧声音。
     */
    public Optional<CapturedAudio> takeCompleted(String deviceId) {
        return Optional.ofNullable(completed.remove(deviceId));
    }

    public Optional<CapturedAudio> takeCompleted(String deviceId, String sessionId) {
        if (deviceId == null || sessionId == null) return Optional.empty();
        CaptureKey key = new CaptureKey(deviceId, sessionId);
        CaptureSession session = sessions.get(key);
        if (session == null) return Optional.empty();
        session.lifecycle.lock();
        try {
            if (session.cancelled || session.consumed || session.captured == null) return Optional.empty();
            session.consumed = true;
            sessions.remove(key, session);
            completedBySession.remove(key, session.captured);
            completed.remove(deviceId, session.captured);
            return Optional.of(session.captured);
        } finally {
            session.lifecycle.unlock();
        }
    }

    public record CapturedAudio(WavPcm.Payload payload, String artifactId, int durationMs, String endReason) {
    }
}
