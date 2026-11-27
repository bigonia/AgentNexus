package com.zwbd.agentnexus.sdui.v2;

import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.v2.audio.UplinkAudioCapture;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** Adapts completed v2 uplink recordings to orchestration's audio payload model. */
@Component
public class V2RecordedAudioAdapter implements FlowRuntimePorts.RecordedAudio {

    private final UplinkAudioCapture uplinkAudio;

    public V2RecordedAudioAdapter(UplinkAudioCapture uplinkAudio) {
        this.uplinkAudio = uplinkAudio;
    }

    @Override
    public void expectCapture(String deviceId, String sessionId) {
        uplinkAudio.expectCapture(deviceId, sessionId);
    }

    @Override
    public void cancelCaptureExpectation(String deviceId, String sessionId) {
        uplinkAudio.cancelCaptureExpectation(deviceId, sessionId);
    }

    @Override
    public void cancelCaptureSession(String deviceId, String sessionId) {
        uplinkAudio.cancelCaptureSession(deviceId, sessionId);
    }

    @Override
    public void abandonCaptureSession(String deviceId, String sessionId) {
        uplinkAudio.abandonCaptureSession(deviceId, sessionId);
    }

    @Override
    public boolean restoreArchivedCapture(String deviceId, String sessionId) {
        return uplinkAudio.restoreArchivedCapture(deviceId, sessionId);
    }

    @Override
    public Optional<FlowRuntimePorts.CapturedAudio> takeCompleted(String deviceId) {
        return adapt(uplinkAudio.takeCompleted(deviceId));
    }

    @Override
    public Optional<FlowRuntimePorts.CapturedAudio> takeCompleted(String deviceId, String sessionId) {
        return adapt(uplinkAudio.takeCompleted(deviceId, sessionId));
    }

    private Optional<FlowRuntimePorts.CapturedAudio> adapt(Optional<UplinkAudioCapture.CapturedAudio> value) {
        return value.map(captured -> {
            var payload = captured.payload();
            return new FlowRuntimePorts.CapturedAudio(new FlowRuntimePorts.AudioPayload(
                    payload.pcm(), payload.sampleRate(), payload.channels(), payload.bitsPerSample()),
                    captured.artifactId());
        });
    }
}
