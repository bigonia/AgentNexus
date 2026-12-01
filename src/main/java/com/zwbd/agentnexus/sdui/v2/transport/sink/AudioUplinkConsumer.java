package com.zwbd.agentnexus.sdui.v2.transport.sink;

/**
 * 上行音频数据的下游消费点。
 *
 * <p>v2 音频通道只负责协议与生命周期（{@code audio.start} → Binary → {@code audio.stop}），
 * PCM 由显式消费者接走。当前 {@code UplinkAudioCapture} 归档完整流，运行时再按业务步骤
 * 取用，避免协议层与业务处理耦合。</p>
 */
public interface AudioUplinkConsumer {

    /** 上行录音流已开始。重复通知必须按幂等处理。 */
    default void onStreamStarted(String deviceId) {
    }

    /** 本地绑定录音携带业务上下文；平台发起的 timed 录音继续使用预登记会话。 */
    default void onStreamStarted(String deviceId, String context) { onStreamStarted(deviceId); }

    /** 收到一段上行 PCM。 */
    void onAudioChunk(String deviceId, byte[] pcm);

    /**
     * 上行音频结束。
     *
     * @param reason 正常结束为 {@code stopped}，异常终止为 {@code buffer_full} 等
     */
    void onStreamEnded(String deviceId, String reason);
}
