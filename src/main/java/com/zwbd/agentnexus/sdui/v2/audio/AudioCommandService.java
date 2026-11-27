package com.zwbd.agentnexus.sdui.v2.audio;

import com.zwbd.agentnexus.sdui.v2.OperationResult;
import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Network PCM playback. New starts replace old network/SD playback; capture remains exclusive. */
@Slf4j
@Service
public class AudioCommandService {

    /** 终端下行音频唯一支持的容器与采样参数（终端接入指南 §9）。 */
    public static final String DOWNLINK_FORMAT = "pcm_s16le";
    public static final int DOWNLINK_SAMPLE_RATE = 22050;
    public static final int DOWNLINK_CHANNELS = 1;
    public static final int DOWNLINK_BITS_PER_SAMPLE = 16;

    private final AudioStreamService streams;
    private final PlatformRequestService requests;
    private final DeviceSender sender;
    private AudioOperationControl control;
    @org.springframework.beans.factory.annotation.Autowired
    public void setControl(AudioOperationControl control) { this.control = control; }

    public AudioCommandService(AudioStreamService streams,
                               PlatformRequestService requests,
                               DeviceSender sender) {
        this.streams = streams;
        this.requests = requests;
        this.sender = sender;
    }

    /**
     * 开始下行播放，按终端唯一支持的格式声明（单声道 pcm_s16le / 22050 Hz）。
     *
     * <p>01§5：录音与播放互斥，正在录音时请求播放返回 {@code busy}，不自动抢占。
     * 本地状态先落定，避免出现"终端已开始播放但平台仍认为在录音"的错位。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> startDownlink(String deviceId) {
        return startDownlink(deviceId, DOWNLINK_SAMPLE_RATE, DOWNLINK_CHANNELS, DOWNLINK_BITS_PER_SAMPLE);
    }

    /**
     * 按一段实际 PCM 的参数开始下行播放。
     *
     * <p>v3 {@code audio.playback.start} 声明格式、采样率与声道数，播放方向由命令名确定。</p>
     *
     * <p>采样参数不匹配时<b>明确失败</b>而不静默下发：终端按声明的参数播放，平台送去的却是别的
     * 采样率，结果是变调快放。那是"成功但错"——比一个清楚的错误更难排查。</p>
     *
     * @param sampleRate     实际 PCM 采样率
     * @param channels       实际声道数
     * @param bitsPerSample  实际位深
     */
    public CompletableFuture<PlatformRequestService.Outcome> startDownlink(String deviceId, int sampleRate,
                                                                          int channels, int bitsPerSample) {
        if (sampleRate != DOWNLINK_SAMPLE_RATE || channels != DOWNLINK_CHANNELS
                || bitsPerSample != DOWNLINK_BITS_PER_SAMPLE) {
            log.warn("下行音频参数与终端支持不符，拒绝下发: device={}, actual={}Hz/{}ch/{}bit, supported={}Hz/{}ch/{}bit",
                    deviceId, sampleRate, channels, bitsPerSample,
                    DOWNLINK_SAMPLE_RATE, DOWNLINK_CHANNELS, DOWNLINK_BITS_PER_SAMPLE);
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.UNSUPPORTED));
        }

        var previous = streams.playbackCheckpoint(deviceId);
        OperationResult local = streams.start(deviceId, AudioStreamService.Direction.DOWNLINK);
        if (!local.ok()) {
            return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure(local.error()));
        }
        var attempted = streams.stateOf(deviceId).orElse(null);
        control.interrupt(deviceId);
        Object version = control.version(deviceId);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("format", DOWNLINK_FORMAT);
        body.put("sample_rate", sampleRate);
        body.put("channels", channels);
        return requests.send(deviceId, V2Names.AUDIO_START, body)
                .handle((outcome, error) -> {
                    if (!control.current(deviceId, version)) return PlatformRequestService.Outcome.failure("cancelled");
                    if (error != null) {
                        streams.abort(deviceId, ProtocolErrors.TIMEOUT);
                        log.warn("下行音频 start 请求异常，已释放本地流: device={}", deviceId, error);
                        return PlatformRequestService.Outcome.failure(ProtocolErrors.TIMEOUT);
                    }
                    if (!outcome.ok()) {
                        // 终端拒绝时回滚本地状态，避免状态悬挂
                        if (!"timeout".equals(outcome.error())) streams.restoreRejectedNetworkStart(deviceId, attempted, previous);
                        else streams.abort(deviceId, outcome.error());
                    }
                    return outcome;
                });
    }

    /** 发送一段下行 PCM。无活动下行流时返回 false，数据被丢弃。 */
    public boolean sendDownlinkAudio(String deviceId, byte[] pcm, Object version) {
        if (streams.directionOf(deviceId) != AudioStreamService.Direction.DOWNLINK) {
            log.debug("无活动下行音频流，PCM 丢弃: device={}", deviceId);
            return false;
        }
        boolean sent = control.sendIfCurrent(deviceId, version,
                () -> sender.sendBinary(deviceId, BinaryDataType.AUDIO_DOWNLINK, pcm));
        if (sent) streams.onDownlinkDataSent(deviceId);
        return sent;
    }

    /** 正常结束下行播放。 */
    public CompletableFuture<PlatformRequestService.Outcome> stopDownlink(String deviceId) {
        return stopDownlink(deviceId, false);
    }

    /** A producer may finish only the playback version it started. */
    public CompletableFuture<PlatformRequestService.Outcome> stopDownlink(String deviceId, boolean immediate,
                                                                         Object producer) {
        var pending = new java.util.concurrent.atomic.AtomicReference<CompletableFuture<PlatformRequestService.Outcome>>();
        boolean current = control.sendIfCurrent(deviceId, producer, () -> {
            pending.set(stopDownlink(deviceId, immediate));
            return true;
        });
        return current ? pending.get() : CompletableFuture.completedFuture(
                PlatformRequestService.Outcome.failure("cancelled"));
    }

    public CompletableFuture<PlatformRequestService.Outcome> stopDownlink(String deviceId, boolean immediate) {
        if (!immediate && streams.directionOf(deviceId) != AudioStreamService.Direction.DOWNLINK) {
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.NO_ACTIVE_STREAM));
        }
        Object version = control.version(deviceId);
        return requests.send(deviceId, V2Names.AUDIO_STOP, immediate ? Map.of("immediate", true) : null)
                .thenApply(outcome -> {
                    if (outcome.ok() && control.current(deviceId, version)
                            && streams.directionOf(deviceId) == AudioStreamService.Direction.DOWNLINK) {
                        streams.stop(deviceId);
                    }
                    return outcome;
                });
    }

    /** Discard queued network PCM only when the failed producer still owns the playback. */
    public CompletableFuture<PlatformRequestService.Outcome> abortDownlink(String deviceId, String reason,
                                                                          Object producer) {
        var outcome = new java.util.concurrent.atomic.AtomicReference<PlatformRequestService.Outcome>();
        boolean current = control.sendIfCurrent(deviceId, producer, () -> {
            if (streams.directionOf(deviceId) != AudioStreamService.Direction.DOWNLINK) {
                outcome.set(PlatformRequestService.Outcome.failure(ProtocolErrors.NO_ACTIVE_STREAM));
                return true;
            }
            requests.send(deviceId, V2Names.AUDIO_STOP, Map.of("immediate", true));
            streams.abort(deviceId, reason == null || reason.isBlank() ? "aborted" : reason);
            outcome.set(PlatformRequestService.Outcome.success());
            return true;
        });
        return CompletableFuture.completedFuture(current ? outcome.get()
                : PlatformRequestService.Outcome.failure("cancelled"));
    }

    public boolean hasActiveStream(String deviceId) {
        return streams.hasActiveStream(deviceId);
    }
}
