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
 * <p>v3 录音期间终端以 Binary {@code 0x11} 上行，以
 * {@code audio.capture.started/stopped} 标记会话边界。异常断流由
 * {@link AudioStreamService} 的超时扫描把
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

    private com.zwbd.agentnexus.sdui.v2.local.LocalRecordingService localRecordings;
    @org.springframework.beans.factory.annotation.Autowired
    public void setLocalRecordings(@org.springframework.context.annotation.Lazy com.zwbd.agentnexus.sdui.v2.local.LocalRecordingService service) { this.localRecordings=service; }

    @Override
    public List<String> names() {
        return List.of(V2Names.AUDIO_CAPTURE_STARTED, V2Names.AUDIO_CAPTURE_STOPPED);
    }

    @Override
    public void onEvent(V2Contexts.EventContext context) {
        String deviceId = context.deviceId();
        if (context.body() != null && "local".equals(context.body().path("mode").asText())) {
            localRecordings.captureEvent(context);
            return;
        }

        if (context.body()==null||!"stream".equals(context.body().path("mode").asText())) return;
        if (V2Names.AUDIO_CAPTURE_STARTED.equals(context.name())) {
            var startResult = audioStreamService.start(deviceId, AudioStreamService.Direction.UPLINK);
            if (!startResult.ok()) {
                log.warn("终端宣告录音开始被拒绝: device={}, error={}", deviceId, startResult.error());
            }
            if (startResult.ok()) {
                uplinkConsumer.onStreamStarted(deviceId, context.body() == null ? null
                        : context.body().path("context").asText(null));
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
