package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.compile.CompileStep;
import com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import com.zwbd.agentnexus.sdui.service.audio.SttProvider;
import com.zwbd.agentnexus.sdui.service.audio.TtsProvider;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.audio.AudioCommandService;
import com.zwbd.agentnexus.sdui.v2.audio.WavPcm;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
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

    private final DisplayCommandService display;
    private final AudioCommandService audio;
    private final SectionViewResolver sectionViews;
    private final DeviceConnectionRegistry connections;
    private final V2ProtocolProperties properties;
    private final ProviderRegistry providers;

    public PlatformStepExecutor(DisplayCommandService display,
                                AudioCommandService audio,
                                SectionViewResolver sectionViews,
                                DeviceConnectionRegistry connections,
                                V2ProtocolProperties properties,
                                ProviderRegistry providers) {
        this.display = display;
        this.audio = audio;
        this.sectionViews = sectionViews;
        this.connections = connections;
        this.properties = properties;
        this.providers = providers;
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
    public StepExecution execute(String deviceId, CompileStep step, InvocationScope scope,
                                 UiResource ui, String sceneId) {
        FlowStep source = step.step();
        if (source == null) {
            return StepExecution.failed(stepAction(step), "平台步骤缺少原始 FlowStep，无法执行");
        }
        String action = source.action();
        return switch (action) {
            case FlowStep.ACTION_PLATFORM_CALLBACK -> StepExecution.skipped("续接标记，无平台动作");
            case FlowStep.ACTION_UI_SHOW -> executeUiShow(deviceId, source, scope, ui, sceneId);
            case "ai.tts" -> executeTts(source, scope);
            case "ai.stt" -> executeStt(source, scope);
            case "audio.play" -> executeAudioPlay(deviceId, source, scope);
            default -> StepExecution.failed(action, "未登记的平台动作: " + action);
        };
    }

    // ── 转换：文本 → 音频 ────────────────────────────────────────────────────

    private StepExecution executeTts(FlowStep step, InvocationScope scope) {
        Object text = scope.resolve(argOf(step, "text"));
        if (!(text instanceof String str) || str.isBlank()) {
            return StepExecution.failed("ai.tts", "ai.tts 需要 with.text（字符串），实际: " + text);
        }
        TtsProvider provider = providers.tts().orElse(null);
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
        detail.put("sampleRate", AudioCommandService.DOWNLINK_SAMPLE_RATE);
        detail.put("channels", AudioCommandService.DOWNLINK_CHANNELS);
        // 产出：音频写回作用域（produces.audio 声明的引用名）
        registerProduce(step, "audio", new WavPcm.Payload(pcm,
                AudioCommandService.DOWNLINK_SAMPLE_RATE,
                AudioCommandService.DOWNLINK_CHANNELS,
                AudioCommandService.DOWNLINK_BITS_PER_SAMPLE, false), scope);
        return StepExecution.ok("ai.tts", detail);
    }

    // ── 转换：音频 → 文本 ────────────────────────────────────────────────────

    private StepExecution executeStt(FlowStep step, InvocationScope scope) {
        Object audioValue = scope.resolve(argOf(step, "audio"));
        byte[] audioBytes = audioValue instanceof WavPcm.Payload payload
                ? payload.pcm() : audioValue instanceof byte[] raw ? raw : null;
        if (audioBytes == null || audioBytes.length == 0) {
            return StepExecution.failed("ai.stt",
                    "ai.stt 需要 with.audio（PCM 载荷），实际: " + audioValue);
        }
        SttProvider provider = providers.stt().orElse(null);
        if (provider == null) {
            return StepExecution.failed("ai.stt", "平台未配置 STT 引擎，无法转写");
        }
        String text = provider.transcribe(audioBytes, "pcm");
        if (text == null || text.isBlank()) {
            return StepExecution.failed("ai.stt", "STT 未转写出声文本");
        }
        registerProduce(step, "text", text, scope);
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("chars", text.length());
        return StepExecution.ok("ai.stt", detail);
    }

    // ── 屏幕：ui.show → display.section.set ─────────────────────────────────

    private StepExecution executeUiShow(String deviceId, FlowStep step, InvocationScope scope,
                                        UiResource ui, String sceneId) {
        if (ui == null) {
            return StepExecution.failed("ui.show", "界面资源不存在: " + step.ui());
        }
        if (!connections.isOnline(deviceId)) {
            return StepExecution.failed("ui.show", "设备不在线，无法下发主视图");
        }
        // 界面静态字段 + 本步 bind 的引用值 → 合成完整 Section 的 fields
        Map<String, Object> fields = new LinkedHashMap<>(ui.fields());
        step.bind().forEach((field, ref) -> {
            Object value = scope.get(ref.name()).orElse(null);
            if (value != null) {
                fields.put(field, value);
            }
        });

        Map<String, Object> section = new LinkedHashMap<>();
        section.put("sectionId", ui.key());
        section.put("sectionType", ui.template());
        section.put("fields", fields);

        PlatformRequestService.Outcome outcome = await(
                display.sendSection(deviceId, section, sceneId));
        if (!outcome.ok()) {
            return StepExecution.failed("ui.show", "display.section.set 下发失败: " + outcome.error());
        }
        // 平台记住当前主视图（v2 无 Patch，后续增量靠它合成）
        sectionViews.remember(deviceId, section, sceneId);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("ui", ui.key());
        detail.put("sectionType", ui.template());
        detail.put("sceneId", sceneId);
        return StepExecution.ok("ui.show", detail);
    }

    // ── 音频：audio.play 下行 ────────────────────────────────────────────────

    private StepExecution executeAudioPlay(String deviceId, FlowStep step, InvocationScope scope) {
        if (!connections.isOnline(deviceId)) {
            return StepExecution.failed("audio.play", "设备不在线，无法下行音频");
        }
        // 来源优先级：with.audio（作用域 PCM）> with.text（即时 TTS）
        Object audioValue = scope.resolve(argOf(step, "audio"));
        if (audioValue != null) {
            WavPcm.Payload payload = audioValue instanceof WavPcm.Payload p
                    ? p : audioValue instanceof byte[] raw
                    ? new WavPcm.Payload(raw, 0, 0, 0, false) : null;
            if (payload == null || payload.isEmpty()) {
                return StepExecution.failed("audio.play", "with.audio 不是有效的 PCM 载荷");
            }
            return deliverPcm(deviceId, payload, Map.of("source", "scope"));
        }
        Object text = scope.resolve(argOf(step, "text"));
        if (text instanceof String str && !str.isBlank()) {
            TtsProvider provider = providers.tts().orElse(null);
            if (provider == null) {
                return StepExecution.failed("audio.play", "平台未配置 TTS 引擎，无法合成文本音频");
            }
            byte[] pcm = provider.synthesize(str);
            if (pcm == null || pcm.length == 0) {
                return StepExecution.failed("audio.play", "TTS 未产出音频");
            }
            return deliverPcm(deviceId, new WavPcm.Payload(pcm,
                    AudioCommandService.DOWNLINK_SAMPLE_RATE,
                    AudioCommandService.DOWNLINK_CHANNELS,
                    AudioCommandService.DOWNLINK_BITS_PER_SAMPLE, false),
                    Map.of("source", "tts"));
        }
        return StepExecution.failed("audio.play", "audio.play 既没有 with.audio 也没有 with.text");
    }

    /**
     * 用 v2 下行音频流播放一段 PCM：{@code audio.start → 二进制帧 → audio.stop}。
     *
     * <p>分片大小取协议单帧上限，不做应用层编号与重传（04§7 首期不含）。载荷不带容器参数时按终端
     * 唯一支持的组合声明，并把"格式是假设的"记进结果——假设可以接受，静默假设不行。</p>
     */
    private StepExecution deliverPcm(String deviceId, WavPcm.Payload payload, Map<String, Object> extra) {
        boolean formatKnown = payload.sampleRate() > 0 && payload.channels() > 0 && payload.bitsPerSample() > 0;
        PlatformRequestService.Outcome started = formatKnown
                ? await(audio.startDownlink(deviceId, payload.sampleRate(), payload.channels(),
                        payload.bitsPerSample()))
                : await(audio.startDownlink(deviceId));
        if (!started.ok()) {
            return StepExecution.failed("audio.play", "audio.start 被拒绝: " + started.error());
        }

        byte[] pcm = payload.pcm();
        int chunkBytes = Math.max(1, properties.getMaxBinaryFrameBytes());
        int offset = 0;
        int chunks = 0;
        while (offset < pcm.length) {
            int length = Math.min(chunkBytes, pcm.length - offset);
            boolean sent;
            try {
                sent = audio.sendDownlinkAudio(deviceId, Arrays.copyOfRange(pcm, offset, offset + length));
            } catch (RuntimeException e) {
                audio.abortDownlink(deviceId, "binary_send_failed");
                return StepExecution.failed("audio.play", "下行音频 Binary 帧发送异常: " + e.getMessage());
            }
            if (!sent) {
                audio.abortDownlink(deviceId, "binary_send_rejected");
                return StepExecution.failed("audio.play", "下行音频 Binary 帧发送失败，已中止当前音频流");
            }
            offset += length;
            chunks++;
        }

        PlatformRequestService.Outcome stopped = await(audio.stopDownlink(deviceId));
        Map<String, Object> detail = new LinkedHashMap<>(extra == null ? Map.of() : extra);
        detail.put("bytes", pcm.length);
        detail.put("chunks", chunks);
        detail.put("formatAssumed", !formatKnown);
        if (!stopped.ok()) {
            audio.abortDownlink(deviceId, "stop_failed");
            return StepExecution.failed("audio.play", "audio.stop 失败: " + stopped.error());
        }
        return StepExecution.ok("audio.play", detail);
    }

    // ── 工具 ────────────────────────────────────────────────────────────────

    /** 取步骤 {@code with} 里某个参数（可能为引用或字面量）。 */
    private static com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument argOf(FlowStep step, String name) {
        return step.with().get(name);
    }

    /** 把一步的产出写回作用域（按 {@code produces.<slot>} 声明的引用名）。 */
    private void registerProduce(FlowStep step, String slot, Object value, InvocationScope scope) {
        ValueReference ref = step.produces().get(slot);
        if (ref != null) {
            scope.put(ref, value);
        }
    }

    private static String stepAction(CompileStep step) {
        if (step.action() != null) {
            return step.action();
        }
        return step.step() == null ? null : step.step().action();
    }

    private PlatformRequestService.Outcome await(CompletableFuture<PlatformRequestService.Outcome> future) {
        try {
            return future.get(properties.getRequestTimeoutMs(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return PlatformRequestService.Outcome.failure("timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PlatformRequestService.Outcome.failure("interrupted");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return PlatformRequestService.Outcome.failure(String.valueOf(cause.getMessage()));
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
