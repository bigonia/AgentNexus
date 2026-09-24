package com.zwbd.agentnexus.sdui.v2.transport.sink;

import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 音频生命周期事件接收器。
 *
 * <p>终端接入指南 §7：录音期间终端以 Binary {@code 0x11} 上行；结束只有
 * {@code audio.stop} 一种显式表达——**没有 {@code audio.abort}**（C4 裁决）。
 * 因此"异常结束"在平台侧靠断流超时收敛：{@link AudioStreamService} 的超时扫描把
 * 长时间没有数据的流按异常终态结束，并保留已收到的部分数据由业务层取舍。</p>
 */
@Slf4j
@Component
public class AudioLifecycleEventSink implements V2Contexts.EventSink {

    private final AudioStreamService audioStreamService;
    private final AudioUplinkConsumer uplinkConsumer;

    public AudioLifecycleEventSink(AudioStreamService audioStreamService, AudioUplinkConsumer uplinkConsumer) {
        this.audioStreamService = audioStreamService;
        this.uplinkConsumer = uplinkConsumer;
    }

    @Override
    public List<String> names() {
        return List.of(V2Names.AUDIO_START, V2Names.AUDIO_STOP);
    }

    @Override
    public void onEvent(V2Contexts.EventContext context) {
        String deviceId = context.deviceId();

        if (V2Names.AUDIO_START.equals(context.name())) {
            String direction = context.body() == null ? null : context.body().path("direction").asText(null);
            // 终端只在本地响应序列触发录音时主动宣告上行流；下行由平台自己发起，因此缺省按上行处理。
            var startDirection = "downlink".equalsIgnoreCase(direction)
                    ? AudioStreamService.Direction.DOWNLINK
                    : AudioStreamService.Direction.UPLINK;
            var startResult = audioStreamService.start(deviceId, startDirection);
            if (!startResult.ok()) {
                log.warn("终端宣告音频流开始被拒绝: device={}, direction={}, error={}",
                        deviceId, startDirection, startResult.error());
            }
            if (startResult.ok() && startDirection == AudioStreamService.Direction.UPLINK) {
                uplinkConsumer.onStreamStarted(deviceId);
            }
            return;
        }

        var result = audioStreamService.stop(deviceId);
        if (!result.ok()) {
            log.debug("音频结束事件无对应活动流: device={}, name={}", deviceId, context.name());
            return;
        }
        log.info("音频流已结束: device={}, name={}", deviceId, context.name());
    }
}
