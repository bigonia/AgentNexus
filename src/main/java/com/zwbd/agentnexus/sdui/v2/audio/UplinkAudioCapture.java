package com.zwbd.agentnexus.sdui.v2.audio;

import com.zwbd.agentnexus.sdui.artifact.SduiArtifactService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceTenantContext;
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

    private final SduiArtifactService artifacts;
    private final DeviceTenantContext deviceTenant;
    private final Map<String, ByteArrayOutputStream> active = new ConcurrentHashMap<>();
    private final Map<String, CapturedAudio> completed = new ConcurrentHashMap<>();

    public UplinkAudioCapture(SduiArtifactService artifacts, DeviceTenantContext deviceTenant) {
        this.artifacts = artifacts;
        this.deviceTenant = deviceTenant;
    }

    @Override
    public void onStreamStarted(String deviceId) {
        active.computeIfAbsent(deviceId, ignored -> new ByteArrayOutputStream());
    }

    @Override
    public void onAudioChunk(String deviceId, byte[] pcm) {
        if (pcm == null || pcm.length == 0) {
            return;
        }
        ByteArrayOutputStream buffer = active.get(deviceId);
        if (buffer == null) {
            log.warn("收到没有开始事件的上行 PCM，已丢弃: device={}", deviceId);
            return;
        }
        synchronized (buffer) {
            buffer.write(pcm, 0, pcm.length);
        }
    }

    @Override
    public void onStreamEnded(String deviceId, String reason) {
        ByteArrayOutputStream buffer = active.remove(deviceId);
        if (buffer == null) {
            return;
        }
        byte[] pcm;
        synchronized (buffer) {
            pcm = buffer.toByteArray();
        }
        if (pcm.length == 0) {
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
        deviceTenant.runWith(deviceId, () -> {
            var artifact = artifacts.save(deviceId, SduiArtifactService.AUDIO_RECORDING,
                    "audio/L16;rate=22050;channels=1", metadata, pcm);
            completed.put(deviceId, new CapturedAudio(
                    new WavPcm.Payload(pcm, SAMPLE_RATE, CHANNELS, BITS_PER_SAMPLE, false),
                    artifact.getArtifactId(), durationMs, String.valueOf(metadata.get("endReason"))));
            log.info("v2 上行录音已归档: device={}, artifact={}, bytes={}, durationMs={}",
                    deviceId, artifact.getArtifactId(), pcm.length, durationMs);
        });
    }

    @Override
    public void onStreamEnded(String deviceId, AudioStreamService.StreamState state) {
        if (state.direction() == AudioStreamService.Direction.UPLINK) {
            onStreamEnded(deviceId, state.endReason());
        }
    }

    @Override
    public void onStreamDiscarded(String deviceId) {
        active.remove(deviceId);
        completed.remove(deviceId);
    }

    /**
     * 取走设备最近完成的一段录音。一次录音只允许注入一次续接，防止后续无关交互复用旧声音。
     */
    public Optional<CapturedAudio> takeCompleted(String deviceId) {
        return Optional.ofNullable(completed.remove(deviceId));
    }

    public record CapturedAudio(WavPcm.Payload payload, String artifactId, int durationMs, String endReason) {
    }
}
