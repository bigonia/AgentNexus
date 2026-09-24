package com.zwbd.agentnexus.sdui.v2.audio;

/**
 * 音频协议状态收敛后的业务通知。
 *
 * <p>生命周期由 {@link AudioStreamService} 唯一裁决，使显式 {@code audio.stop}、缓冲区满和
 * 超时终止走同一条业务收口路径。</p>
 */
public interface AudioStreamLifecycleListener {

    /** 音频流已经正常或异常结束。 */
    void onStreamEnded(String deviceId, AudioStreamService.StreamState state);

    /** 业务主动清理，不应将尚未完成的流作为可续接产物保留。 */
    void onStreamDiscarded(String deviceId);
}
