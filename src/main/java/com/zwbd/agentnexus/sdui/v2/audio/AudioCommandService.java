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

/**
 * 下行音频下发。
 *
 * <p>04_PROTOCOL_MODEL.md §7：{@code JSON audio.start → Binary audio data → JSON audio.stop / audio.abort}。
 * 平台发起 {@code audio.start} 表示下行播放；上行录音由终端在本地响应序列中自行开始（例如
 * {@code button.down → audio.record.start}），并通过 {@code audio.start} 事件宣告，平台只跟踪状态。</p>
 *
 * <p>§7 同时规定首期不使用 {@code stream_id}、分片序号、确认位置、重传；跨连接只依赖设备唯一
 * 活动音频状态和有界缓冲继续传输。</p>
 */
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
     * <p>01§5：录音与播放互斥，正在录音时请求播放默认返回 {@code audio_busy}，不自动抢占。
     * 本地状态先落定，避免出现"终端已开始播放但平台仍认为在录音"的错位。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> startDownlink(String deviceId) {
        return startDownlink(deviceId, DOWNLINK_SAMPLE_RATE, DOWNLINK_CHANNELS, DOWNLINK_BITS_PER_SAMPLE);
    }

    /**
     * 按一段实际 PCM 的参数开始下行播放。
     *
     * <p>{@code audio.start} 的 body <b>必须</b>带 {@code direction}（指南 §9：
     * {@code {"direction":"download","format":"pcm_s16le","sample_rate":22050,"channels":1}}）。
     * 早期实现发的是空 body，终端直接以 {@code invalid_request} 拒绝，而平台侧只能看到一个
     * 请求失败、看不出是字段缺失——整条"平台产出内容 → 设备播放"的链路就这样断在最前面。</p>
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

        OperationResult local = streams.start(deviceId, AudioStreamService.Direction.DOWNLINK);
        if (!local.ok()) {
            return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure(local.error()));
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("direction", "download");
        body.put("format", DOWNLINK_FORMAT);
        body.put("sample_rate", sampleRate);
        body.put("channels", channels);
        return requests.send(deviceId, V2Names.AUDIO_START, body)
                .thenApply(outcome -> {
                    if (!outcome.ok()) {
                        // 终端拒绝时回滚本地状态，避免状态悬挂
                        streams.abort(deviceId, outcome.error());
                    }
                    return outcome;
                });
    }

    /** 发送一段下行 PCM。无活动下行流时返回 false，数据被丢弃。 */
    public boolean sendDownlinkAudio(String deviceId, byte[] pcm) {
        if (streams.directionOf(deviceId) != AudioStreamService.Direction.DOWNLINK) {
            log.debug("无活动下行音频流，PCM 丢弃: device={}", deviceId);
            return false;
        }
        return sender.sendBinary(deviceId, BinaryDataType.AUDIO_DOWNLINK, pcm);
    }

    /** 正常结束下行播放。 */
    public CompletableFuture<PlatformRequestService.Outcome> stopDownlink(String deviceId) {
        if (streams.directionOf(deviceId) != AudioStreamService.Direction.DOWNLINK) {
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.NO_ACTIVE_STREAM));
        }
        return requests.send(deviceId, V2Names.AUDIO_STOP, Map.of())
                .thenApply(outcome -> {
                    streams.stop(deviceId);
                    return outcome;
                });
    }

    /**
     * 异常终止下行播放。
     *
     * <p><b>v2 不再有 {@code audio.abort}</b>：终端能力清单与接入指南 §7 都只有
     * {@code audio.start} / {@code audio.stop}（C4 裁决：终端不支持 abort）。因此平台侧
     * 的异常结束只剩自己的状态收敛——本地立即置为异常终态，并停止继续发送 PCM；
     * 终端侧的残留播放由它对断流的超时判断自行结束。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> abortDownlink(String deviceId, String reason) {
        if (streams.directionOf(deviceId) != AudioStreamService.Direction.DOWNLINK) {
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.NO_ACTIVE_STREAM));
        }
        String normalized = reason == null || reason.isBlank() ? "aborted" : reason;
        streams.abort(deviceId, normalized);
        log.info("下行音频本地异常终止（不下发 audio.abort）: device={}, reason={}", deviceId, normalized);
        return CompletableFuture.completedFuture(PlatformRequestService.Outcome.success());
    }

    public boolean hasActiveStream(String deviceId) {
        return streams.hasActiveStream(deviceId);
    }
}
