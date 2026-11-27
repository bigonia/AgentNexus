package com.zwbd.agentnexus.sdui.v2.debug;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import com.zwbd.agentnexus.sdui.v2.display.DisplaySessionService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.SduiV2MessageRouter;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Device-debug application operations and projections. */
@Service
@RequiredArgsConstructor
@Slf4j
public class DebugManagementService implements DebugOperations {

    private final PlatformRequestDispatcher dispatcher;
    private final DebugStorageService storageDebug;
    private final CapabilityManagementQuery capabilities;
    private final DisplaySessionService displaySessions;
    private final DisplayCommandService displayCommands;
    private final SectionViewResolver sectionViews;
    private final PrimaryViewPublisher primaryViewPublisher;
    private final ScreenOwnership screenOwnership;
    private final DebugRequestJournal requestJournal;
    private final BusinessConfigService businessConfigs;
    private final AudioStreamService audioStreams;
    private final PlatformRequestService platformRequests;
    private final DeviceSender deviceSender;
    private final SduiV2MessageRouter messageRouter;
    private final ProviderRegistry providers;
    private final com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.RecordedAudio recordedAudio;

    private final com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery ownedDevices;

    public RecordingState recordingState(String deviceId) {
        if (ownedDevices.findOwned(deviceId).isEmpty()) throw new DebugOperationCatalog.Rejected("设备不存在或不属于当前账号");
        boolean online = capabilities.online(deviceId);
        return new RecordingState(deviceId, online,
                online && audioStreams.directionOf(deviceId) == AudioStreamService.Direction.UPLINK);
    }

    public RecordingResult finishRecording(String deviceId) {
        if (ownedDevices.findOwned(deviceId).isEmpty()) throw new DebugOperationCatalog.Rejected("设备不存在或不属于当前账号");
        // The stop command is issued by the debug recording button before this call.
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            var captured = recordedAudio.takeCompleted(deviceId);
            if (captured.isPresent()) {
                var audio = captured.get();
                var transcript = com.zwbd.agentnexus.sdui.orchestration.runtime.AudioActionSupport
                        .transcribe(providers, audio.payload());
                return new RecordingResult(audio.artifactId(), audio.payload().pcm().length,
                        transcript.text(), transcript.error(), null);
            }
            try { Thread.sleep(25); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return new RecordingResult(null, 0, null, null, "等待录音被中断");
            }
        }
        return new RecordingResult(null, 0, null, null, "设备未上报可用音频");
    }

    private com.zwbd.agentnexus.sdui.agent.AgentLightSequenceService rgb;

    @org.springframework.beans.factory.annotation.Autowired
    public void setRgb(com.zwbd.agentnexus.sdui.agent.AgentLightSequenceService service) { this.rgb = service; }

    private void validateRgb(String device, DebugOperationCatalog.Definition definition, Map<String, Object> params) {
        if (rgb == null || !definition.command().startsWith("feedback.rgb.")) return;
        try { rgb.preflightCommand(device, definition.command(), params); }
        catch (IllegalArgumentException invalid) { throw new DebugOperationCatalog.Rejected(invalid.getMessage()); }
    }

    private final DebugOperationCatalog debugOperations = new DebugOperationCatalog();

    public DebugRequestResult request(String deviceId, DebugRequest request) {
        var admitted = debugOperations.validate(request.name(), request.params(), capabilities, deviceId);
        validateRgb(deviceId, admitted, request.params());
        if (admitted.operation().name().equals("debug.playback.stop")
                && audioStreams.directionOf(deviceId) == AudioStreamService.Direction.DOWNLINK)
            dispatcher.signalAudioReplacement(deviceId);
        // Revalidate in the serialized task: capabilities can change while waiting for the lane.
        return dispatcher.onDevice(deviceId, () -> {
            var definition = debugOperations.validate(request.name(), request.params(), capabilities, deviceId);
            validateRgb(deviceId, definition, request.params());
            if (definition.operation().name().equals("debug.recording.set")) {
                if (ownedDevices.findOwned(deviceId).isEmpty()) throw new DebugOperationCatalog.Rejected("设备不存在或不属于当前账号");
                return project(dispatcher.setRecording(deviceId, definition, (Boolean) request.params().get("active")));
            }
            return project(definition.command().equals(V2Names.STORAGE_FORMAT)
                    ? storageDebug.format(deviceId, definition, request.params())
                    : dispatcher.dispatchOperation(deviceId, definition, request.params()));
        });
    }

    public DebugRequestResult publishView(String deviceId, DebugViewRequest request) {
        PlatformRequestDispatcher.Result result = dispatcher.publishView(deviceId, request);
        if (result.ok()) {
            screenOwnership.clear(deviceId);
        }
        return project(result);
    }

    public DebugRequestResult publishImage(String deviceId, byte[] image) {
        var result = dispatcher.publishImageFile(deviceId, image);
        if (result.ok()) screenOwnership.clear(deviceId);
        return project(result);
    }

    public DebugRequestResult sendViewFrame(String deviceId, byte[] frame) {
        return project(dispatcher.sendViewFrame(deviceId, frame));
    }

    public DebugRequestResult completeView(String deviceId) {
        return project(dispatcher.completeView(deviceId));
    }

    public ViewState viewState(String deviceId) {
        DisplaySessionService.DeviceDisplayState state = displaySessions.snapshot(deviceId);
        PrimaryView primaryView = sectionViews.snapshot(deviceId)
                .map(snapshot -> new PrimaryView(snapshot.section(), snapshot.sceneId())).orElse(null);
        ScreenOwner owner = screenOwnership.find(deviceId)
                .map(value -> new ScreenOwner(value.businessId(), value.deploymentId(), 
                        value.flowKey(), value.triggerSource() == null ? "" : value.triggerSource(),
                        value.triggeredAt())).orElse(null);
        return new ViewState(deviceId, capabilities.online(deviceId),
                state.mode() == null ? null : state.mode().name().toLowerCase(),
                state.imageBytesReceived(), state.canvasFramesReceived(), state.canvasFramesRejected(),
                displaySessions.imageSpec(deviceId).map(spec -> new ImageSpecProjection(spec.width(), spec.height(),
                        spec.format(), spec.expectedBytes())).orElse(null), displaySessions.canvasSpec(deviceId)
                        .map(spec -> new CanvasSpecProjection(spec.width(), spec.height(), spec.paletteSize(),
                                spec.maxFps() == null ? 0 : spec.maxFps())).orElse(null),
                primaryView, owner);
    }

    public ViewState clearViewState(String deviceId) {
        displayCommands.clear(deviceId);
        return viewState(deviceId);
    }

    public BusinessConfigStatus businessConfigStatus(String deviceId) {
        return businessConfigs.effectiveDeviceState(deviceId)
                .map(state -> new BusinessConfigStatus(deviceId, capabilities.online(deviceId), true,
                        state.primaryInstanceId(), state.instanceCount(), state.appliedAt(), state.confirmedByDevice(),
                        state.config().scenes().size(), state.config().bindingCount(),
                        state.config().scenes().stream().map(scene -> scene.id()).toList()))
                .orElseGet(() -> new BusinessConfigStatus(deviceId, capabilities.online(deviceId), false,
                        null, 0, null, null, 0, 0, List.of()));
    }

    public TransportDiagnostics transportDiagnostics(String deviceId) {
        return new TransportDiagnostics(deviceId, "current_connection", capabilities.online(deviceId),
                platformRequests.pendingCount(deviceId), deviceSender.inFlight(deviceId),
                messageRouter.rejectedEnvelopes(deviceId), messageRouter.droppedBinaryFrames(deviceId),
                deviceSender.droppedCanvasFrames(deviceId));
    }

    public AudioDiagnostics audioDiagnostics(String deviceId) {
        return new AudioDiagnostics(deviceId, "current_connection", capabilities.online(deviceId),
                audioStreams.stateOf(deviceId).orElse(null));
    }

    /** Send converted PCM through the same active downlink stream used by business audio playback. */
    public AudioUploadResult sendAudio(String deviceId, byte[] pcm) {
        if (audioStreams.directionOf(deviceId) == AudioStreamService.Direction.UPLINK)
            return new AudioUploadResult(deviceId, false, 0, 0, "busy", "设备正在录音");
        if (pcm != null && pcm.length > 0 && pcm.length % 2 == 0 && pcm.length <= 2 * 1024 * 1024) dispatcher.signalAudioReplacement(deviceId);
        return dispatcher.onDevice(deviceId, () -> sendAudioExclusive(deviceId, pcm));
    }

    /** Test-only audio entry point: synthesize supplied text locally, then use the normal device downlink. */
    public AudioUploadResult synthesizeAndSendAudio(String deviceId, String text) {
        if (text == null || text.isBlank()) {
            return new AudioUploadResult(deviceId, false, 0, 0, "invalid_value", "请输入要合成的文本");
        }
        if (text.length() > 500) {
            return new AudioUploadResult(deviceId, false, 0, 0, "invalid_value", "测试文本不能超过 500 个字符");
        }
        var provider = providers.tts().orElse(null);
        if (provider == null) {
            return new AudioUploadResult(deviceId, false, 0, 0, "tts_unavailable", "未配置本地 TTS 引擎");
        }
        long synthesisStarted = System.nanoTime();
        byte[] pcm = provider.synthesize(text);
        log.info("调试 TTS 合成: device={}, chars={}, elapsedMs={}, pcmBytes={}", deviceId,
                text.length(), (System.nanoTime() - synthesisStarted) / 1_000_000,
                pcm == null ? 0 : pcm.length);
        if (pcm == null || pcm.length == 0) {
            return new AudioUploadResult(deviceId, false, 0, 0, "tts_unavailable", "TTS 合成失败或未产出音频");
        }
        return sendAudio(deviceId, pcm);
    }

    /** Generate a small neutral test tone without involving business flows or audio assets. */
    public AudioUploadResult sendTestTone(String deviceId, String tone) {
        try {
            return sendAudio(deviceId, com.zwbd.agentnexus.sdui.orchestration.runtime.AudioActionSupport.tone(tone));
        } catch (IllegalArgumentException failure) {
            return new AudioUploadResult(deviceId, false, 0, 0, "invalid_value", failure.getMessage());
        }
    }

    private AudioUploadResult sendAudioExclusive(String deviceId, byte[] pcm) {
        if (pcm == null || pcm.length == 0 || pcm.length % 2 != 0) {
            return new AudioUploadResult(deviceId, false, 0, 0, "invalid_value", "PCM 必须是非空的 16-bit little-endian 数据");
        }
        if (pcm.length > 2 * 1024 * 1024) {
            return new AudioUploadResult(deviceId, false, 0, 0, "invalid_value", "单次调试音频不能超过 2 MiB（约 47 秒）");
        }
        if (!capabilities.online(deviceId)) {
            return new AudioUploadResult(deviceId, false, 0, 0, "not_connected", "终端当前离线");
        }
        boolean audioStartDeclared = capabilities.actions(deviceId).stream()
                .anyMatch(action -> "audio.playback.start".equals(action.name()) && action.usableInRequest());
        if (!audioStartDeclared) {
            return new AudioUploadResult(deviceId, false, 0, 0, "unsupported", "设备未声明可用的 audio.playback.start 请求");
        }
        long startRequestedAt = System.nanoTime();
        PlatformRequestDispatcher.Result started = dispatcher.dispatch(deviceId, "audio.playback.start", java.util.Map.of());
        long startAckMs = (System.nanoTime() - startRequestedAt) / 1_000_000;
        if (!started.ok()) {
            return new AudioUploadResult(deviceId, false, 0, 0, started.error(),
                    "开始播放失败: " + (started.error() == null ? "unknown_error" : started.error()));
        }
        Object audioVersion = dispatcher.audioVersion(deviceId);
        // The terminal guide's reference frame is 20 ms of PCM: 441 mono samples at 22050 Hz.
        final int frameBytes = 882;
        int sentBytes = 0;
        int sentFrames = 0;
        long transmissionStarted = System.nanoTime();
        long previousFrameStarted = transmissionStarted;
        long maxFrameGapNanos = 0;
        long maxWriteNanos = 0;
        int slowWrites = 0;
        for (int offset = 0; offset < pcm.length; offset += frameBytes) {
            if (!dispatcher.audioCurrent(deviceId, audioVersion)) {
                return new AudioUploadResult(deviceId, false, sentBytes, sentFrames, "interrupted", "音频被调试操作替换");
            }
            int length = Math.min(frameBytes, pcm.length - offset);
            byte[] frame = java.util.Arrays.copyOfRange(pcm, offset, offset + length);
            long frameStarted = System.nanoTime();
            if (sentFrames > 0) maxFrameGapNanos = Math.max(maxFrameGapNanos, frameStarted - previousFrameStarted);
            previousFrameStarted = frameStarted;
            if (!dispatcher.sendDownlinkAudio(deviceId, frame, audioVersion)) {
                log.warn("音频下行发送失败: device={}, bytesSent={}, framesSent={}, elapsedMs={}",
                        deviceId, sentBytes, sentFrames, (System.nanoTime() - transmissionStarted) / 1_000_000);
                dispatcher.abortDownlinkAudio(deviceId, "debug_audio_send_failed", audioVersion);
                return new AudioUploadResult(deviceId, false, sentBytes, sentFrames, "not_connected",
                        "终端连接中断或音频帧发送失败；已结束本地下行会话");
            }
            long writeNanos = System.nanoTime() - frameStarted;
            maxWriteNanos = Math.max(maxWriteNanos, writeNanos);
            if (writeNanos > 20_000_000L) slowWrites++;
            sentBytes += length;
            sentFrames++;
            // Write time is part of the PCM clock; sleeping a fixed 20 ms after each write
            // accumulates transport overhead and can starve the terminal's playback buffer.
            long nextFrameAt = transmissionStarted + sentBytes * 1_000_000_000L / 44_100L;
            long waitNanos = nextFrameAt - System.nanoTime();
            if (offset + length < pcm.length && waitNanos > 0) {
                try {
                    java.util.concurrent.TimeUnit.NANOSECONDS.sleep(waitNanos);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    dispatcher.abortDownlinkAudio(deviceId, "debug_audio_interrupted", audioVersion);
                    return new AudioUploadResult(deviceId, false, sentBytes, sentFrames, "interrupted",
                            "音频发送被中断；已结束本地下行会话");
                }
            }
        }
        long sendElapsedMs = (System.nanoTime() - transmissionStarted) / 1_000_000;
        log.info("音频下行发送汇总: device={}, pcmBytes={}, frames={}, nominalMs={}, sendMs={}, "
                        + "startAckMs={}, maxWriteMs={}, maxFrameGapMs={}, slowWrites={}",
                deviceId, sentBytes, sentFrames, sentBytes * 1000L / 44_100L, sendElapsedMs,
                startAckMs, maxWriteNanos / 1_000_000.0, maxFrameGapNanos / 1_000_000.0, slowWrites);
        long stopRequestedAt = System.nanoTime();
        var stopped = dispatcher.finishDownlinkAudio(deviceId, audioVersion);
        log.info("音频下行结束确认: device={}, ok={}, error={}, elapsedMs={}", deviceId,
                stopped.ok(), stopped.error(), (System.nanoTime() - stopRequestedAt) / 1_000_000);
        if (!stopped.ok()) {
            dispatcher.abortDownlinkAudio(deviceId, "debug_audio_stop_failed", audioVersion);
            return new AudioUploadResult(deviceId, false, sentBytes, sentFrames, stopped.error(),
                    "音频帧已发送，但结束播放失败: " + (stopped.error() == null ? "unknown_error" : stopped.error()));
        }
        return new AudioUploadResult(deviceId, true, sentBytes, sentFrames, null, null);
    }

    public RepublishResult republishView(String deviceId) {
        PlatformRequestDispatcher.Result outcome = dispatcher.republishView(deviceId);
        return new RepublishResult(deviceId, capabilities.online(deviceId), outcome.ok(), outcome.error(),
                primaryViewPublisher.currentSceneId(deviceId).orElse(null),
                sectionViews.snapshot(deviceId).isPresent());
    }

    public AvailableRequests availableRequests(String deviceId) {
        return new AvailableRequests(deviceId, capabilities.online(deviceId),
                debugOperations.available(capabilities, deviceId).stream()
                        .filter(operation -> rgb == null || !operation.name().startsWith("debug.light.")
                                || rgb.supports(deviceId, debugOperations.require(operation.name()).command())).toList(),
                rgb == null ? null : rgb.declaration(deviceId));
    }

    public RequestHistory requestHistory(String deviceId, int limit) {
        return new RequestHistory(deviceId, requestJournal.journal(deviceId, limit));
    }

    public Optional<DebugJournalEntry> requestDetail(String deviceId, String requestId) {
        return requestJournal.entry(deviceId, requestId);
    }

    private static DebugRequestResult project(PlatformRequestDispatcher.Result result) {
        return new DebugRequestResult(result.requestId(), result.name(), result.ok(), result.error(),
                result.declared(), result.reachable(), result.extra());
    }
}
