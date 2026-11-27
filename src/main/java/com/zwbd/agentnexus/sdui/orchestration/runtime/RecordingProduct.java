package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.AudioPayload;

/** 一次采集的统一产物。原声立即可用，文本按需转写并缓存。 */
public record RecordingProduct(AudioPayload audio, String text, String transcriptionError) {
    public RecordingProduct(AudioPayload audio) {
        this(audio, null, null);
    }
}
