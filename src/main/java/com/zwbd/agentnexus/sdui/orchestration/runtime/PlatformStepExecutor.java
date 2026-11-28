package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialPlayer;
import com.zwbd.agentnexus.sdui.orchestration.plan.PlanStep;
import com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry;
import com.zwbd.agentnexus.sdui.orchestration.contract.SttProvider;
import com.zwbd.agentnexus.sdui.orchestration.contract.TtsProvider;
import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 执行"留在平台"的新模型平台步骤（M6）。
 *
 * <p>执行器按<b>环节模型的动作名</b>分派，面向 {@code SceneCompiler} 编译出的有序
 * {@code platformSteps}。</p>
 *
 * <h2>动作分派</h2>
 * <ul>
 *   <li><b>{@code ai.tts}</b>（平台转换，不选目标）：{@code with.text} → {@link TtsProvider#synthesize}
 *       → 产出 PCM 写回作用域（{@code produces.audio}）。它<b>不</b>直接下发音频，只是产出一个值，
 *       供后续 {@code audio.play} 步骤引用（业务模型 §5.5：转换是普通步骤，产出只在本次交互内可见）。</li>
 *   <li><b>{@code ai.stt}</b>（平台转换，不选目标）：{@code with.audio} → {@link SttProvider#transcribe}
 *       → 产出文本写回作用域（{@code produces.text}）。音频由 v2 上行流归档，并在续接时注入作用域。</li>
 *   <li><b>{@code ui.show}</b>（屏幕下发）：{@code ui} + {@code bind} → 渲染成单 Section →
 *       {@code display.section.set}，携带 {@code scene_id} 原子激活规则组（§15.7 硬约束）。</li>
 *   <li><b>{@code audio.play}</b>（音频下行）：{@code with.audio}（作用域里的 PCM）或
 *       {@code with.text}（即时 TTS）→ {@code audio.start → 二进制帧 → audio.stop}。</li>
 *   <li>续接后的设备动作：按设备 Schema 的 {@code usableIn=request} 门禁，通过 v2 请求通道下发。</li>
 *   <li><b>{@code platform.callback}</b>：续接标记，用户不可见，跳过（no-op）。</li>
 * </ul>
 *
 * <h2>为什么产出去作用域，而不是直接下发</h2>
 * <p>转换（{@code ai.stt}/{@code ai.tts}）与消费（{@code audio.play}/{@code ui.show}）是两个独立步骤，
 * 由配置顺序连接。产出只有进作用域，后一个步骤才能按 {@code @引用} 取到。这与"终端本地响应序列"
 * 的静态性无关——平台步骤天然是动态的，值作用域就是它们的连接方式。</p>
 */
@Slf4j
@Service
public class PlatformStepExecutor {

    private static final long DEFAULT_TOGGLE_RECORDING_MAX_DURATION_MS = 120_000L;

    private final FlowRuntimePorts.DeviceCommands commands;
    private final FlowRuntimePorts.ViewState viewState;
    private final ProviderRegistry providers;
    private final FlowRuntimePorts.RecordedAudio recordedAudio;
    private final BusinessMaterialPlayer materials;

    @Value("${sdui.audio.toggle-recording-max-duration-ms:120000}")
    private long toggleRecordingMaxDurationMs = DEFAULT_TOGGLE_RECORDING_MAX_DURATION_MS;

    public PlatformStepExecutor(FlowRuntimePorts.DeviceCommands commands,
                                FlowRuntimePorts.ViewState viewState,
                                ProviderRegistry providers,
                                FlowRuntimePorts.RecordedAudio recordedAudio,
                                BusinessMaterialPlayer materials) {
        this.commands = commands;
        this.viewState = viewState;
        this.providers = providers;
        this.recordedAudio = recordedAudio;
        this.materials = materials;
    }

    /**
     * 执行一个平台步骤。
     *
     * @param deviceId 步骤归属设备（跨设备步骤已由调用方换成对端设备）
     * @param step     编译出的平台步骤（携带原始 {@link FlowStep}）
     * @param scope    本次交互的值作用域（取 {@code @引用}、写 {@code produces}）
     * @param ui       界面资源（{@code ui.show} 需要；其它步骤可为 {@code null}）
     * @param sceneId  该环节对应的规则组 id（{@code ui.show} 下发时原子激活；可为 {@code null}）
     */
    private com.zwbd.agentnexus.sdui.resource.creation.StudioCreationService creations;

    @org.springframework.beans.factory.annotation.Autowired
    public void setCreations(com.zwbd.agentnexus.sdui.resource.creation.StudioCreationService service) { this.creations = service; }

    private com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenStore tokenStore;

    @org.springframework.beans.factory.annotation.Autowired
    public void setTokenStore(com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenStore store) { this.tokenStore = store; }

    public StepExecution execute(String deviceId, PlanStep step, InvocationScope scope,
                                 UiResource ui, String sceneId, String deploymentId) {
        FlowStep source = step.step();
        if (source == null) {
            return StepExecution.failed(stepAction(step), "平台步骤缺少原始 FlowStep，无法执行");
        }
        String action = source.action();
        try {
        return switch (action) {
            case FlowStep.ACTION_PLATFORM_CALLBACK -> StepExecution.skipped("续接标记，无平台动作");
            case FlowStep.ACTION_UI_SHOW -> executeUiShow(deviceId, source, scope, ui, sceneId, deploymentId);
            case "ai.tts" -> executeTts(source, scope);
            case "ai.stt" -> executeStt(source, scope);
            case "audio.play" -> executeAudioPlay(deviceId, source, scope);
            case "audio.record" -> executeAudioRecord(deviceId, source, scope);
            case "image.show" -> executeImageShow(deviceId, source, scope, sceneId);
            case "light.sequence", "display.canvas" -> {
                var result = creations.execute(deviceId, source, scope, sceneId);
                yield new StepExecution(result.ok(), action, result.detail(), result.error());
            }
            case "canvas.play" -> executeCanvasPlay(deviceId, source, scope, sceneId);
            default -> executeDeviceAction(deviceId, source, scope);
        };
        } catch (IllegalArgumentException failure) {
            return StepExecution.failed(action, failure.getMessage());
        }
    }

    private StepExecution executeImageShow(String deviceId, FlowStep step, InvocationScope scope, String sceneId) {
        if (!commands.isOnline(deviceId)) return StepExecution.failed("image.show", "设备不在线");
        if (argOf(step, "image") instanceof com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Catalog input) {
            return StepExecution.ok("image.show", materials.show(deviceId, input, sceneId));
        }
        FlowRuntimePorts.CommandResult result;
        try { result = commands.showImage(deviceId, scope.resolve(argOf(step, "image")), sceneId).get(90, TimeUnit.SECONDS); }
        catch (Exception error) { return StepExecution.failed("image.show", error.getMessage()); }
        return result.ok() ? StepExecution.ok("image.show", Map.of("state", "displayed"))
                : StepExecution.failed("image.show", result.error());
    }

    private StepExecution executeCanvasPlay(String deviceId, FlowStep step, InvocationScope scope, String sceneId) {
        if (!commands.isOnline(deviceId)) return StepExecution.failed("canvas.play", "设备不在线");
        Object source = scope.resolve(argOf(step, "image"));
        IndexedImageEncoder.IndexedFrame frame;
        try {
            frame = IndexedImageEncoder.encode(source);
        } catch (IllegalArgumentException error) {
            return StepExecution.failed("canvas.play", error.getMessage());
        }
        FlowRuntimePorts.CommandResult open = await(commands.openCanvas(deviceId, frame.width(), frame.height(),
                frame.palette(), sceneId));
        if (!open.ok()) return StepExecution.failed("canvas.play", "Canvas 会话打开失败: " + open.error());
        if (!commands.sendCanvasFrame(deviceId, frame.bytes())) {
            return StepExecution.failed("canvas.play", "Canvas 帧发送失败");
        }
        FlowRuntimePorts.CommandResult close = await(commands.closeCanvas(deviceId));
        if (!close.ok()) return StepExecution.failed("canvas.play", "Canvas 会话关闭失败: " + close.error());
        return StepExecution.ok("canvas.play", Map.of("state", "displayed"));
    }

    /** Physical microphone ownership: at most one actively recording flow per device. */
    private final ConcurrentMap<String, RecordingSession> recordingOwners = new ConcurrentHashMap<>();
    /** Logical toggle sessions survive a forced stop so their own artifact can still be consumed later. */
    private final ConcurrentMap<String, RecordingSession> recordingSessions = new ConcurrentHashMap<>();

    private static String recordingSessionKey(String deviceId, String invocationId) {
        return deviceId + ":" + invocationId;
    }

    private static final class RecordingSession {
        private final String invocationId;
        private final String captureId;
        private volatile long startedAtMillis;
        private volatile long captureStoppedAtMillis;
        private volatile boolean captureStopped;
        private volatile boolean timeoutStopped;
        private volatile boolean needsCaptureExpectation;

        private RecordingSession(String invocationId) {
            this(invocationId, java.util.UUID.randomUUID().toString());
        }

        private RecordingSession(String invocationId, String captureId) {
            this.invocationId = invocationId;
            this.captureId = captureId;
        }
    }

    /** Rebuild the platform-side toggle owner from a persisted suspended run after process restart. */
    public boolean restoreToggleRecording(String deviceId, String invocationId, String captureId,
                                          long startedAtMillis, boolean captureStopped,
                                          long captureStoppedAtMillis, boolean timeoutStopped) {
        if (deviceId == null || invocationId == null || captureId == null || startedAtMillis <= 0) return false;
        String key = recordingSessionKey(deviceId, invocationId);
        RecordingSession existing = recordingSessions.get(key);
        if (existing != null) return existing.captureId.equals(captureId);
        RecordingSession candidate = new RecordingSession(invocationId, captureId);
        candidate.startedAtMillis = startedAtMillis;
        candidate.captureStopped = captureStopped;
        candidate.captureStoppedAtMillis = captureStoppedAtMillis;
        candidate.timeoutStopped = timeoutStopped;
        if (captureStopped) {
            candidate.needsCaptureExpectation = !recordedAudio.restoreArchivedCapture(deviceId, captureId);
            if (candidate.needsCaptureExpectation) recordedAudio.expectCapture(deviceId, captureId);
            recordingSessions.putIfAbsent(key, candidate);
            return true;
        }
        RecordingSession owner = recordingOwners.putIfAbsent(deviceId, candidate);
        if (owner != null) {
            if (!owner.invocationId.equals(invocationId) || !owner.captureId.equals(captureId)) return false;
            candidate = owner;
        }
        recordingSessions.putIfAbsent(key, candidate);
        recordedAudio.expectCapture(deviceId, captureId);
        return true;
    }

    /**
     * The flow remains suspended while a toggle capture is open. Stop the physical capture after the
     * configured limit, but keep its logical owner so the next toggle resumes that flow and consumes
     * the artifact produced by the timeout stop instead of starting another recording.
     */
    @Scheduled(fixedDelayString = "${sdui.audio.toggle-recording-timeout-scan-ms:1000}")
    public void stopExpiredToggleRecordings() {
        long maxDuration = Math.max(1_000L, toggleRecordingMaxDurationMs);
        long now = System.currentTimeMillis();
        recordingOwners.forEach((deviceId, session) -> {
            if (session.startedAtMillis <= 0 || now - session.startedAtMillis < maxDuration) return;
            synchronized (session) {
                if (recordingOwners.get(deviceId) != session || session.captureStopped
                        || session.startedAtMillis <= 0
                        || System.currentTimeMillis() - session.startedAtMillis < maxDuration) return;
                if (!commands.isOnline(deviceId)) {
                    log.warn("录音达到最长时限但设备离线，等待后续清理: device={}, invocation={}",
                            deviceId, session.invocationId);
                    return;
                }
                try {
                    FlowRuntimePorts.CommandResult stopped = await(commands.requestAction(deviceId,
                            "audio.capture.stop", Map.of()));
                    if (stopped.ok()) {
                        session.captureStopped = true;
                        session.captureStoppedAtMillis = System.currentTimeMillis();
                        session.timeoutStopped = true;
                        recordingOwners.remove(deviceId, session);
                        log.warn("toggle 录音达到最长时限，采集已停止并保留业务续接: device={}, invocation={}, maxDurationMs={}",
                                deviceId, session.invocationId, maxDuration);
                    } else {
                        log.warn("toggle 录音超时停止失败: device={}, invocation={}, error={}",
                                deviceId, session.invocationId, stopped.error());
                    }
                } catch (RuntimeException failure) {
                    log.warn("toggle 录音超时停止请求异常: device={}, invocation={}",
                            deviceId, session.invocationId, failure);
                }
            }
        });
    }

    /** Physical stop has already been acknowledged by the debug dispatcher. */
    public void markDebugCaptureStopped(String deviceId) {
        RecordingSession owner = recordingOwners.get(deviceId);
        if (owner != null) synchronized (owner) {
            owner.captureStopped = true;
            owner.captureStoppedAtMillis = System.currentTimeMillis();
        }
    }

    public void cancelRecording(String deviceId, String invocationId) {
        RecordingSession session = recordingSessions.get(recordingSessionKey(deviceId, invocationId));
        if (session == null) return;
        synchronized (session) {
            recordingSessions.remove(recordingSessionKey(deviceId, invocationId), session);
            recordingOwners.remove(deviceId, session);
            recordedAudio.cancelCaptureSession(deviceId, session.captureId);
            if (session.captureStopped || !commands.isOnline(deviceId)) return;
            try {
                commands.requestAction(deviceId, "audio.capture.stop", Map.of());
            } catch (RuntimeException failure) {
                log.warn("清理采集会话时停止录音失败: device={}", deviceId, failure);
            }
        }
    }

    /** True after the physical capture timed out while its logical toggle still awaits resumption. */
    public boolean isToggleRecordingTimeoutStopped(String deviceId, String invocationId) {
        RecordingSession session = recordingSessions.get(recordingSessionKey(deviceId, invocationId));
        return session != null && session.timeoutStopped;
    }

    public long toggleRecordingStoppedAt(String deviceId, String invocationId) {
        RecordingSession session = recordingSessions.get(recordingSessionKey(deviceId, invocationId));
        return session == null ? 0L : session.captureStoppedAtMillis;
    }

    /** Releases expired logical ownership while leaving an already archived artifact intact. */
    public void abandonExpiredRecording(String deviceId, String invocationId, String captureId) {
        RecordingSession session = recordingSessions.remove(recordingSessionKey(deviceId, invocationId));
        if (session != null) {
            recordingOwners.remove(deviceId, session);
            recordedAudio.abandonCaptureSession(deviceId, session.captureId);
        } else if (captureId != null && !captureId.isBlank()) {
            recordedAudio.abandonCaptureSession(deviceId, captureId);
        }
    }

    private com.zwbd.agentnexus.sdui.v2.audio.AudioOperationControl audioControl;
    @org.springframework.beans.factory.annotation.Autowired
    public void setAudioControl(com.zwbd.agentnexus.sdui.v2.audio.AudioOperationControl control) { this.audioControl = control; }
    private Object audioVersion(String deviceId) { return audioControl == null ? null : audioControl.version(deviceId); }
    private boolean audioCurrent(String deviceId, Object version) { return audioControl == null || audioControl.current(deviceId, version); }

    private StepExecution executeAudioRecord(String deviceId, FlowStep step, InvocationScope scope) {
        if (!commands.isOnline(deviceId)) {
            return StepExecution.failed("audio.record", "设备不在线，无法录音");
        }
        Object mode = scope.resolve(argOf(step, "mode"));
        if (mode == null && argOf(step, "mode") instanceof com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Reference) {
            return StepExecution.failed("audio.record", "采集方式引用不存在");
        }
        if (mode == null || "toggle".equals(mode)) return toggleRecording(deviceId, step, scope);
        if (!"timed".equals(mode)) return StepExecution.failed("audio.record", "采集方式必须是 toggle 或 timed");
        if (recordingOwners.containsKey(deviceId)) return StepExecution.failed("audio.record", "设备已有采集会话");
        Object requestedDuration = scope.resolve(argOf(step, "duration_ms"));
        if (argOf(step, "duration_ms") instanceof com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Reference
                && requestedDuration == null) {
            return StepExecution.failed("audio.record", "duration_ms 引用值不存在");
        }
        int durationMs = requestedDuration == null ? 5000
                : requestedDuration instanceof Number number ? number.intValue() : -1;
        if (durationMs < 1 || durationMs > 30000
                || (requestedDuration instanceof Number number && number.doubleValue() != durationMs)) {
            return StepExecution.failed("audio.record", "duration_ms 必须是 1～30000 的整数");
        }
        // A new capture must never consume a previous interaction's recording.
        String captureId = java.util.UUID.randomUUID().toString();
        Object audioVersion = audioVersion(deviceId);
        recordedAudio.expectCapture(deviceId, captureId);
        FlowRuntimePorts.CommandResult started = await(commands.requestAction(deviceId,
                "audio.capture.start", Map.of()));
        if (!started.ok()) {
            recordedAudio.cancelCaptureExpectation(deviceId, captureId);
            return StepExecution.failed("audio.record", "开始录音失败: " + started.error());
        }
        try {
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMs);
            while (System.nanoTime() < until && audioCurrent(deviceId, audioVersion)) Thread.sleep(25);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            commands.requestAction(deviceId, "audio.capture.stop", Map.of());
            return StepExecution.failed("audio.record", "录音等待被中断");
        }
        FlowRuntimePorts.CommandResult stopped = await(commands.requestAction(deviceId,
                "audio.capture.stop", Map.of()));
        if (!stopped.ok()) {
            return StepExecution.failed("audio.record", "停止录音失败: " + stopped.error());
        }
        if (!audioCurrent(deviceId, audioVersion)) {
            recordedAudio.cancelCaptureSession(deviceId, captureId);
            log.info("定时采集被调试操作中断: device={}", deviceId);
            return StepExecution.failed("audio.record", "采集被调试操作中断");
        }
        return finishRecording(deviceId, step, scope, captureId, false);
    }

    private StepExecution toggleRecording(String deviceId, FlowStep step, InvocationScope scope) {
        String logicalKey = recordingSessionKey(deviceId, scope.invocationId());
        RecordingSession session = recordingSessions.get(logicalKey);
        if (session == null) {
            RecordingSession candidate = new RecordingSession(scope.invocationId());
            session = recordingOwners.putIfAbsent(deviceId, candidate);
            if (session == null) {
                session = candidate;
                recordingSessions.put(logicalKey, session);
            }
        }
        if (session != null && !session.invocationId.equals(scope.invocationId())) {
            return StepExecution.failed("audio.record", "设备正在执行另一采集环节");
        }
        if (session != null && session.captureStopped) {
            if (session.needsCaptureExpectation) {
                if (!recordedAudio.restoreArchivedCapture(deviceId, session.captureId)) {
                    recordedAudio.expectCapture(deviceId, session.captureId);
                }
                session.needsCaptureExpectation = false;
            }
            return finishRecording(deviceId, step, scope, session.captureId, true);
        }
        if (session == null) {
            return StepExecution.failed("audio.record", "设备正在执行另一采集环节");
        }
        if (session.startedAtMillis <= 0) {
            recordedAudio.expectCapture(deviceId, session.captureId);
            FlowRuntimePorts.CommandResult started = await(commands.requestAction(deviceId,
                    "audio.capture.start", Map.of()));
            if (!started.ok()) {
                recordedAudio.cancelCaptureExpectation(deviceId, session.captureId);
                recordingSessions.remove(logicalKey, session);
                recordingOwners.remove(deviceId, session);
                return StepExecution.failed("audio.record", "开始录音失败: " + started.error());
            }
            session.startedAtMillis = System.currentTimeMillis();
            return StepExecution.ok("audio.record", Map.of("awaitingStop", true,
                    "captureId", session.captureId, "startedAtMillis", session.startedAtMillis));
        }
        if (!session.invocationId.equals(scope.invocationId())) {
            return StepExecution.failed("audio.record", "设备正在执行另一采集环节");
        }
        synchronized (session) {
            if (recordingOwners.get(deviceId) != session) {
                return StepExecution.failed("audio.record", "录音会话已结束");
            }
            if (!session.captureStopped) {
                FlowRuntimePorts.CommandResult stopped = await(commands.requestAction(deviceId,
                        "audio.capture.stop", Map.of()));
                if (!stopped.ok()) return StepExecution.failed("audio.record", "停止录音失败: " + stopped.error());
                session.captureStopped = true;
                session.captureStoppedAtMillis = System.currentTimeMillis();
            }
            recordingOwners.remove(deviceId, session);
        }
        return finishRecording(deviceId, step, scope, session.captureId, true);
    }

    private StepExecution finishRecording(String deviceId, FlowStep step, InvocationScope scope, String captureId,
                                          boolean suspendWhileArtifactArrives) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (System.nanoTime() < deadline) {
            Optional<FlowRuntimePorts.CapturedAudio> captured = recordedAudio.takeCompleted(deviceId, captureId);
            if (captured.isPresent() && !captured.get().payload().isEmpty()) {
                FlowRuntimePorts.CapturedAudio audio = captured.get();
                registerProduce(step, "result", new RecordingProduct(audio.payload()), scope);
                Map<String, Object> detail = new LinkedHashMap<>();
                detail.put("bytes", audio.payload().pcm().length);
                detail.put("artifactId", audio.artifactId());
                recordingSessions.remove(recordingSessionKey(deviceId, scope.invocationId()));
                return StepExecution.ok("audio.record", detail);
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return StepExecution.failed("audio.record", "等待录音归档被中断");
            }
        }
        if (suspendWhileArtifactArrives) {
            RecordingSession session = recordingSessions.get(recordingSessionKey(deviceId, scope.invocationId()));
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("awaitingStop", true);
            detail.put("awaitingArtifact", true);
            detail.put("captureId", captureId);
            if (session != null) {
                detail.put("startedAtMillis", session.startedAtMillis);
                detail.put("captureStopped", session.captureStopped);
                detail.put("captureStoppedAtMillis", session.captureStoppedAtMillis);
                detail.put("timeoutStopped", session.timeoutStopped);
            }
            return StepExecution.ok("audio.record", detail);
        }
        return StepExecution.failed("audio.record", "录音已停止，但设备未上报可用音频");
    }

    private StepExecution executeDeviceAction(String deviceId, FlowStep step, InvocationScope scope) {
        String action = step.action();
        if (!step.isDeviceStep()) {
            return StepExecution.failed(action, "未登记的平台动作: " + action);
        }
        Map<String, Object> parameters = new LinkedHashMap<>();
        for (Map.Entry<String, com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument> entry
                : step.with().entrySet()) {
            Object value = scope.resolve(entry.getValue());
            if (entry.getValue() instanceof com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Reference
                    && value == null) {
                return StepExecution.failed(action, "参数 " + entry.getKey()
                        + " 引用值不存在: @" + entry.getValue().reference().name());
            }
            parameters.put(entry.getKey(), value);
        }
        FlowRuntimePorts.CommandResult result = await(commands.requestAction(deviceId, action, parameters));
        if (!result.ok()) {
            return StepExecution.failed(action, "设备动作 " + action + " 请求失败: " + result.error());
        }
        // Execution summaries are retained and visible in the management UI; record keys, never argument values.
        return StepExecution.ok(action, Map.of("target", deviceId,
                "parameterNames", List.copyOf(parameters.keySet())));
    }

    // ── 转换：文本 → 音频 ────────────────────────────────────────────────────

    private StepExecution executeTts(FlowStep step, InvocationScope scope) {
        Object text = textValue(scope, argOf(step, "text"));
        if (!(text instanceof String str) || str.isBlank()) {
            return StepExecution.failed("ai.tts", "ai.tts 需要 with.text（字符串），实际: " + text);
        }
        var provider = providers.tts().orElse(null);
        if (provider == null) {
            return StepExecution.failed("ai.tts", "平台未配置 TTS 引擎，无法合成语音");
        }
        byte[] pcm = provider.synthesize(str);
        if (pcm == null || pcm.length == 0) {
            return StepExecution.failed("ai.tts", "TTS 未产出音频");
        }
        // TtsProvider 契约：16-bit signed LE mono 22050 Hz，与终端下行唯一支持的组合一致。
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("bytes", pcm.length);
        detail.put("sampleRate", 22050);
        detail.put("channels", 1);
        // 产出：音频写回作用域（produces.audio 声明的引用名）
        registerProduce(step, "audio", new FlowRuntimePorts.AudioPayload(pcm, 22050, 1, 16), scope);
        return StepExecution.ok("ai.tts", detail);
    }

    // ── 转换：音频 → 文本 ────────────────────────────────────────────────────

    private StepExecution executeStt(FlowStep step, InvocationScope scope) {
        Object audioValue = scope.resolve(argOf(step, "audio"));
        if (audioValue instanceof RecordingProduct product) audioValue = product.audio();
        byte[] audioBytes = audioValue instanceof FlowRuntimePorts.AudioPayload payload
                ? payload.pcm() : audioValue instanceof byte[] raw ? raw : null;
        if (audioBytes == null || audioBytes.length == 0) {
            return StepExecution.failed("ai.stt",
                    "ai.stt 需要 with.audio（PCM 载荷），实际: " + audioValue);
        }
        var provider = providers.stt().orElse(null);
        if (provider == null) {
            return StepExecution.failed("ai.stt", "平台未配置 STT 引擎，无法转写");
        }
        String text = provider.transcribe(audioBytes, "pcm");
        if (text == null || text.isBlank()) text = "";
        registerProduce(step, "text", text, scope);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("chars", text.length());
        detail.put("recognized", !text.isEmpty());
        return StepExecution.ok("ai.stt", detail);
    }

    // ── 屏幕：ui.show → display.section.set ─────────────────────────────────

    private StepExecution executeUiShow(String deviceId, FlowStep step, InvocationScope scope,
                                        UiResource ui, String sceneId, String deploymentId) {
        if (ui == null) {
            return StepExecution.failed("ui.show", "界面资源不存在: " + step.ui());
        }
        if (!commands.isOnline(deviceId)) {
            return StepExecution.failed("ui.show", "设备不在线，无法下发主视图");
        }
        // 界面静态字段 + 本步 bind 的字面量或引用值 → 合成完整 Section 的 fields
        Map<String, Object> fields = new LinkedHashMap<>(ui.fields());
        for (var binding : step.bind().entrySet()) {
            var argument = binding.getValue();
            Object value = scope.resolve(argument);
            if (argument.isReference() && value == null) {
                return StepExecution.failed("ui.show", "产物尚未生成: " + argument.reference().wire());
            }
            if ("@".equals(value)) return StepExecution.failed("ui.show", "尚未选择产物");
            if (value instanceof RecordingProduct || value instanceof FlowRuntimePorts.AudioPayload) {
                value = textValue(scope, argument);
            }
            if (value != null) fields.put(binding.getKey(), value);
        }
        // 菜单项 token 在定义里是 @flowKey 占位；换成该部署签发的上报 token，终端选中后平台才能反查到环节。
        if ("menu_section".equals(ui.template())) {
            fields = fieldsWithMenuTokens(deviceId, deploymentId, fields);
        }

        Map<String, Object> section = new LinkedHashMap<>();
        section.put("sectionId", ui.key());
        section.put("sectionType", ui.template());
        section.put("fields", fields);

        FlowRuntimePorts.CommandResult outcome = await(commands.showSection(deviceId, section, sceneId));
        if (!outcome.ok()) {
            return StepExecution.failed("ui.show", "display.section.set 下发失败: " + outcome.error());
        }
        // 平台记住当前完整主视图，供同一场景重推与重连恢复使用。
        viewState.remember(deviceId, section, sceneId);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("ui", ui.key());
        detail.put("sectionType", ui.template());
        detail.put("sceneId", sceneId);
        return StepExecution.ok("ui.show", detail);
    }

    /** 把 menu_section 每个 item 的 {@code @flowKey} 占位换成该部署该环节签发的上报 token。 */
    private Map<String, Object> fieldsWithMenuTokens(String deviceId, String deploymentId,
                                                     Map<String, Object> fields) {
        Object rawItems = fields.get("items");
        if (!(rawItems instanceof java.util.List<?> items)) {
            return fields;
        }
        java.util.List<Object> substituted = new java.util.ArrayList<>();
        for (Object raw : items) {
            if (!(raw instanceof Map<?, ?> item)) {
                substituted.add(raw);
                continue;
            }
            Map<String, Object> copy = new java.util.LinkedHashMap<>();
            item.forEach((key, value) -> copy.put(String.valueOf(key), value));
            Object token = copy.get("token");
            if (token instanceof String text && text.startsWith("@") && tokenStore != null) {
                String flowKey = text.substring(1);
                tokenStore.findLiveReport(deviceId, deploymentId, flowKey)
                        .map(com.zwbd.agentnexus.sdui.orchestration.contract.InteractionToken::token)
                        .ifPresent(reportToken -> copy.put("token", reportToken));
            }
            substituted.add(copy);
        }
        Map<String, Object> result = new java.util.LinkedHashMap<>(fields);
        result.put("items", substituted);
        return result;
    }

    // ── 音频：audio.play 下行 ────────────────────────────────────────────────

    private StepExecution executeAudioPlay(String deviceId, FlowStep step, InvocationScope scope) {
        if (!commands.isOnline(deviceId)) {
            return StepExecution.failed("audio.play", "设备不在线，无法下行音频");
        }
        // 来源优先级：with.audio（作用域 PCM）> with.text（即时 TTS）
        long sourceCount = java.util.stream.Stream.of("source", "audio", "text", "tone")
                .filter(step.with()::containsKey).count();
        if (sourceCount != 1) return StepExecution.failed("audio.play", "请选择且只选择一种播放输入：文字、音频或提示音");
        if (step.with().containsKey("tone")) {
            Object tone = scope.resolve(argOf(step, "tone"));
            try {
                return deliverPcm(deviceId, new FlowRuntimePorts.AudioPayload(
                        AudioActionSupport.tone(String.valueOf(tone)), 22050, 1, 16), Map.of("source", "tone"));
            } catch (IllegalArgumentException failure) {
                return StepExecution.failed("audio.play", failure.getMessage());
            }
        }
        String input = step.with().containsKey("source") ? "source"
                : step.with().containsKey("audio") ? "audio" : "text";
        if (argOf(step, input) instanceof com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Catalog catalog) {
            return StepExecution.ok("audio.play", materials.play(deviceId, catalog));
        }
        Object source = scope.resolve(argOf(step, input));
        if (source instanceof RecordingProduct product) source = product.audio();
        if (source instanceof FlowRuntimePorts.AudioPayload payload) {
            if (payload.isEmpty()) return StepExecution.failed("audio.play", "采集产物没有原始音频");
            return deliverPcm(deviceId, payload, Map.of("source", "recording"));
        }
        if (source instanceof byte[] raw && raw.length > 0) {
            return deliverPcm(deviceId, new FlowRuntimePorts.AudioPayload(raw, 0, 0, 0), Map.of("source", "scope"));
        }
        if (source instanceof String text && !text.isBlank() && !"@".equals(text)) {
            var provider = providers.tts().orElse(null);
            if (provider == null) return StepExecution.failed("audio.play", "平台未配置 TTS 引擎，无法合成文本音频");
            byte[] pcm = provider.synthesize(text);
            if (pcm == null || pcm.length == 0) return StepExecution.failed("audio.play", "TTS 未产出音频");
            return deliverPcm(deviceId, new FlowRuntimePorts.AudioPayload(pcm, 22050, 1, 16), Map.of("source", "tts"));
        }
        return StepExecution.failed("audio.play", "播放资源暂无内容，请先生成音频或文本资源");
    }

    /**
     * 用 v2 下行音频流播放一段 PCM：{@code audio.start → 二进制帧 → audio.stop}。
     *
     * <p>分片大小取协议单帧上限，不做应用层编号与重传（04§7 首期不含）。载荷不带容器参数时按终端
     * 唯一支持的组合声明，并把"格式是假设的"记进结果——假设可以接受，静默假设不行。</p>
     */
    private StepExecution deliverPcm(String deviceId, FlowRuntimePorts.AudioPayload payload, Map<String, Object> extra) {
        boolean formatKnown = payload.sampleRate() > 0 && payload.channels() > 0 && payload.bitsPerSample() > 0;
        FlowRuntimePorts.CommandResult started = await(commands.startAudio(deviceId,
                formatKnown ? payload.sampleRate() : 22050,
                formatKnown ? payload.channels() : 1,
                formatKnown ? payload.bitsPerSample() : 16));
        if (!started.ok()) {
            return StepExecution.failed("audio.play", "audio.start 被拒绝: " + started.error());
        }

        Object audioVersion = audioVersion(deviceId);
        byte[] pcm = payload.pcm();
        int chunkBytes = Math.max(1, commands.maxBinaryFrameBytes());
        int offset = 0;
        int chunks = 0;
        while (offset < pcm.length) {
            if (!audioCurrent(deviceId, audioVersion)) {
                log.info("业务播放被调试操作中断: device={}", deviceId);
                return StepExecution.failed("audio.play", "播放被调试操作中断");
            }
            int length = Math.min(chunkBytes, pcm.length - offset);
            boolean sent;
            try {
                sent = commands.sendAudio(deviceId, Arrays.copyOfRange(pcm, offset, offset + length), audioVersion);
            } catch (RuntimeException e) {
                commands.abortAudio(deviceId, "binary_send_failed", audioVersion);
                return StepExecution.failed("audio.play", "下行音频 Binary 帧发送异常: " + e.getMessage());
            }
            if (!sent) {
                commands.abortAudio(deviceId, "binary_send_rejected", audioVersion);
                return StepExecution.failed("audio.play", "下行音频 Binary 帧发送失败，已中止当前音频流");
            }
            offset += length;
            chunks++;
        }

        FlowRuntimePorts.CommandResult stopped = await(commands.stopAudio(deviceId, audioVersion));
        Map<String, Object> detail = new LinkedHashMap<>(extra == null ? Map.of() : extra);
        detail.put("bytes", pcm.length);
        detail.put("chunks", chunks);
        detail.put("formatAssumed", !formatKnown);
        if (!stopped.ok()) {
            commands.abortAudio(deviceId, "stop_failed", audioVersion);
            return StepExecution.failed("audio.play", "audio.stop 失败: " + stopped.error());
        }
        return StepExecution.ok("audio.play", detail);
    }

    // ── 工具 ────────────────────────────────────────────────────────────────

    /** 取步骤 {@code with} 里某个参数（可能为引用或字面量）。 */
    private static com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument argOf(FlowStep step, String name) {
        return step.with().get(name);
    }

    /** 同一产物按使用位置取文本，缓存 STT 结果；失败不会破坏原声。 */
    private Object textValue(InvocationScope scope, com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument argument) {
        Object raw = scope.resolve(argument);
        RecordingProduct product = raw instanceof RecordingProduct value ? value
                : raw instanceof FlowRuntimePorts.AudioPayload audio ? new RecordingProduct(audio) : null;
        if (product == null) return raw;
        if (product.text() != null) return product.text();
        if (product.transcriptionError() != null) throw new IllegalArgumentException(product.transcriptionError());
        var transcript = AudioActionSupport.transcribe(providers, product.audio());
        RecordingProduct resolved = new RecordingProduct(product.audio(), transcript.text(), transcript.error());
        if (argument != null && argument.isReference()) scope.put(argument.reference(), resolved);
        if (resolved.text() == null) throw new IllegalArgumentException("采集产物转写失败: " + resolved.transcriptionError());
        return resolved.text();
    }

    /** 把一步的产出写回作用域（按 {@code produces.<slot>} 声明的引用名）。 */
    private void registerProduce(FlowStep step, String slot, Object value, InvocationScope scope) {
        ValueReference ref = step.produces().get(slot);
        if (ref != null) {
            scope.put(ref, value);
        }
    }

    private static String stepAction(PlanStep step) {
        if (step.action() != null) {
            return step.action();
        }
        return step.step() == null ? null : step.step().action();
    }

    private FlowRuntimePorts.CommandResult await(CompletableFuture<FlowRuntimePorts.CommandResult> future) {
        try {
            return future.get(commands.requestTimeoutMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return new FlowRuntimePorts.CommandResult(false, "timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new FlowRuntimePorts.CommandResult(false, "interrupted");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return new FlowRuntimePorts.CommandResult(false, String.valueOf(cause.getMessage()));
        }
    }

    /**
     * 单步执行结果。
     *
     * @param ok    是否完成平台侧职责（{@code skipped} 也算完成——没有要做的）
     * @param action 动作名
     * @param detail 供运行记录留痕的结构化细节
     * @param error  失败原因（{@code ok=false} 时非空）
     */
    public record StepExecution(boolean ok, String action, Map<String, Object> detail, String error) {

        static StepExecution ok(String action, Map<String, Object> detail) {
            return new StepExecution(true, action, detail == null ? Map.of() : detail, null);
        }

        static StepExecution skipped(String note) {
            return new StepExecution(true, FlowStep.ACTION_PLATFORM_CALLBACK,
                    Map.of("note", note), null);
        }

        static StepExecution failed(String action, String error) {
            return new StepExecution(false, action, Map.of(), error);
        }
    }
}
