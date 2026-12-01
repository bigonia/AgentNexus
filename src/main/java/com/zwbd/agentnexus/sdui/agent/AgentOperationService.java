package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.orchestration.catalog.CapabilityPackaging;
import com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership;
import com.zwbd.agentnexus.sdui.v2.audio.AudioConversionService;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.audio.WavPcm;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.capability.V2CapabilityProjection;
import com.zwbd.agentnexus.sdui.v2.debug.DebugOperations;
import com.zwbd.agentnexus.sdui.v2.debug.DebugViewRequest;
import com.zwbd.agentnexus.sdui.v2.debug.PlatformRequestDispatcher;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Agent 接入的原子操作（AGENT_ACCESS_DESIGN §3）。
 *
 * <h2>按外部使用意图定义粒度</h2>
 * <p>一次对外调用在平台内部组合多个步骤（§3.2）：播报文字 = TTS + 音频适配 + 传输 + 播放；
 * 显示图片 = 查询屏幕与适配尺寸 + 文件分块传输 + 显示确认。调用方只提交意图级参数与本次资源。</p>
 *
 * <h2>不造第二份执行逻辑</h2>
 * <p>七类操作全部落在既有链路上：音频三类经调试台的统一音频下行（
 * {@link DebugOperations}：在线检查、能力门禁、会话互斥、20ms 节奏、帧确认都在那里）；
 * 灯光经调试域统一出站（{@link PlatformRequestDispatcher}：Schema 门禁 + 请求确认）；
 * 页面、普通图片与 Canvas 经显示命令服务（{@link DisplayCommandService}），普通图片与 Canvas
 * 使用独立编码。本类只补设备归属校验、意图级参数规整和审计。</p>
 *
 * <h2>简单执行响应（§3.3）</h2>
 * <p>直接返回成功或失败与必要原因，不引入执行状态机。成功响应对应"本次请求可取得的
 * 终端响应确认"（各操作的确认点写在能力档案的 {@code confirmation} 字段），
 * 不把音频请求成功表述为整段音频已经播放结束。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AgentOperationService {
    private com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry;
    private com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor sceneTasks;
    private com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope sceneTenant;

    @org.springframework.beans.factory.annotation.Autowired
    public void setSceneRuntime(com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry registry,
            com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor tasks,
            com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenant) {
        this.sceneRegistry = registry; this.sceneTasks = tasks; this.sceneTenant = tenant;
    }

    private com.zwbd.agentnexus.sdui.scene.TerminalSceneService sceneService;
    @org.springframework.beans.factory.annotation.Autowired
    public void setSceneService(@org.springframework.context.annotation.Lazy com.zwbd.agentnexus.sdui.scene.TerminalSceneService service) {
        this.sceneService = service;
    }

    private String agentRule(String deviceId) {
        var foreground = sceneRegistry == null ? null : sceneRegistry.foreground(deviceId);
        return foreground != null && com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry.HOME.equals(foreground.scene)
                ? com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry.HOME_RULE : null;
    }

    private static final Set<String> TONES = Set.of("short", "double", "low");
    private static final int MAX_SPEAK_CHARS = 500;
    private static final int MAX_CANVAS_FRAMES = 120;
    private static final int DEFAULT_FPS = 10;

    /** 错误名：对外稳定取值（reason 给人读，error 给程序判断）。 */
    public static final String ERR_DEVICE_NOT_FOUND = "device_not_found";
    public static final String ERR_DEVICE_OFFLINE = "device_offline";
    public static final String ERR_CAPABILITY_NOT_SYNCED = "capability_not_synced";
    public static final String ERR_UNSUPPORTED = ProtocolErrors.UNSUPPORTED;
    public static final String ERR_INVALID_VALUE = ProtocolErrors.INVALID_VALUE;
    public static final String ERR_AUDIO_BUSY = ProtocolErrors.AUDIO_BUSY;
    public static final String ERR_TTS_UNAVAILABLE = "tts_unavailable";
    public static final String ERR_AUDIO_DECODE_FAILED = "audio_decode_failed";
    public static final String ERR_TIMEOUT = ProtocolErrors.TIMEOUT;
    public static final String ERR_INTERNAL = "internal_error";

    private final AgentDeviceService devices;
    private final CapabilityQueryService capabilities;
    private final DebugOperations debug;
    private final PlatformRequestDispatcher dispatcher;
    private final DisplayCommandService display;
    private final ScreenOwnership screenOwnership;
    private final ProviderRegistry providers;
    private final AudioStreamService audioStreams;
    private final AudioConversionService audioConversion;
    private final AgentAccessLogRepository accessLog;
    private final ObjectMapper objectMapper;
    private final com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService materials;
    private final com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialPlayer materialPlayer;
    private final AgentMaterialPlaybackService materialPlayback;

    // ── 结果模型 ────────────────────────────────────────────────────────────

    /**
     * 一次原子操作的简单响应。
     *
     * @param ok     本次请求是否取得终端响应确认
     * @param error  稳定错误名（失败时非空）
     * @param reason 给调用方读的失败原因（失败时尽量非空）
     * @param detail 结构化执行细节（成功时：帧数/字节数等量级信息）
     */
    public record AgentResult(boolean ok, String operation, String deviceId, String error, String reason,
                              Map<String, Object> detail) {

        static AgentResult ok(String operation, String deviceId, Map<String, Object> detail) {
            return new AgentResult(true, operation, deviceId, null, null,
                    detail == null ? Map.of() : detail);
        }

        static AgentResult fail(String operation, String deviceId, String error, String reason) {
            return new AgentResult(false, operation, deviceId, error, reason, Map.of());
        }
    }

    // ── 音频三类 ────────────────────────────────────────────────────────────

    /** 播报文字：TTS 合成 → 音频下行。确认点：终端确认接收全部音频帧。 */
    public AgentResult speak(String entry, String deviceId, String text) {
        Map<String, Object> summary = Map.of("text", text == null ? "" : abbreviate(text));
        if (text != null && !text.isBlank() && text.length() <= MAX_SPEAK_CHARS && providers.tts().isPresent())
            signalPlaybackReplacement(deviceId);
        AgentResult result = execute("speak", deviceId, "audio.play", () -> {
            if (text == null || text.isBlank()) {
                return AgentResult.fail("speak", deviceId, ERR_INVALID_VALUE, "text 不能为空");
            }
            if (text.length() > MAX_SPEAK_CHARS) {
                return AgentResult.fail("speak", deviceId, ERR_INVALID_VALUE,
                        "text 不能超过 " + MAX_SPEAK_CHARS + " 个字符");
            }
            AgentResult busy = audioBusyCheck("speak", deviceId);
            if (busy != null) return busy;
            if (providers.tts().isEmpty()) {
                return AgentResult.fail("speak", deviceId, ERR_TTS_UNAVAILABLE, "平台未配置 TTS 引擎");
            }
            return fromAudio("speak", deviceId, debug.synthesizeAndSendAudio(deviceId, text));
        });
        audit(entry, deviceId, "speak", result, summary);
        return result;
    }

    /** 播放内置提示音（short / double / low）。确认点：终端确认接收全部音频帧。 */
    public AgentResult tone(String entry, String deviceId, String tone) {
        Map<String, Object> summary = Map.of("tone", tone == null ? "" : tone);
        if (tone != null && TONES.contains(tone)) signalPlaybackReplacement(deviceId);
        AgentResult result = execute("tone", deviceId, "audio.play", () -> {
            if (tone == null || !TONES.contains(tone)) {
                return AgentResult.fail("tone", deviceId, ERR_INVALID_VALUE,
                        "tone 必须是 short / double / low 之一");
            }
            AgentResult busy = audioBusyCheck("tone", deviceId);
            if (busy != null) return busy;
            return fromAudio("tone", deviceId, debug.sendTestTone(deviceId, tone));
        });
        audit(entry, deviceId, "tone", result, summary);
        return result;
    }

    /** 播放一次上传的音频：解码为 22050Hz 单声道 16bit PCM → 音频下行。 */
    public AgentResult playAudio(String entry, String deviceId, byte[] audio, String sourceDescription) {
        Map<String, Object> summary = Map.of("bytes", audio == null ? 0 : audio.length);
        byte[] decoded = null;
        try { if (audio != null && audio.length > 0) decoded = decodePcm(audio); }
        catch (IllegalArgumentException invalidSource) { /* The operation below reports the decode failure. */ }
        byte[] preparedPcm = decoded;
        if (preparedPcm != null && preparedPcm.length > 0 && preparedPcm.length <= AgentProfileService.MAX_PCM_BYTES)
            signalPlaybackReplacement(deviceId);
        AgentResult result = execute("play_audio", deviceId, "audio.play", () -> {
            if (audio == null || audio.length == 0) {
                return AgentResult.fail("play_audio", deviceId, ERR_INVALID_VALUE,
                        "audio 不能为空（" + sourceDescription + "）");
            }
            AgentResult busy = audioBusyCheck("play_audio", deviceId);
            if (busy != null) return busy;
            byte[] pcm = preparedPcm;
            if (pcm == null) {
                return AgentResult.fail("play_audio", deviceId, ERR_AUDIO_DECODE_FAILED,
                        "音频无法解码（" + sourceDescription + "）；支持 WAV 及常见格式，需可被 ffmpeg 解码");
            }
            if (pcm.length > AgentProfileService.MAX_PCM_BYTES) {
                return AgentResult.fail("play_audio", deviceId, ERR_INVALID_VALUE,
                        "转码后 PCM 超过 " + AgentProfileService.MAX_PCM_BYTES + " 字节（约 47 秒），请截短音频");
            }
            return fromAudio("play_audio", deviceId, debug.sendAudio(deviceId, pcm));
        });
        audit(entry, deviceId, "play_audio", result, summary);
        return result;
    }

    private com.zwbd.agentnexus.sdui.v2.transport.RgbCommandControl rgbControl;

    @org.springframework.beans.factory.annotation.Autowired
    public void setRgbControl(com.zwbd.agentnexus.sdui.v2.transport.RgbCommandControl control) { this.rgbControl = control; }

    // ── 灯光 ────────────────────────────────────────────────────────────────

    /** 设置 RGB 指示灯。确认点：终端确认 feedback.rgb.set。 */
    public AgentResult light(String entry, String deviceId, Integer r, Integer g, Integer b,
                             Integer brightness, String mode) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("r", r);
        summary.put("g", g);
        summary.put("b", b);
        summary.put("brightness", brightness);
        if (mode != null) summary.put("mode", mode);
        AgentResult result = execute("light", deviceId, AgentProfileService.ACTION_LIGHT_ON, () -> {
            CapabilitySchemaV2.ActionSpec spec = capabilities.schemaOf(deviceId)
                    .map(schema -> schema.action(AgentProfileService.ACTION_LIGHT_ON)).orElse(null);
            String valueError = lightValueError(spec, "r", r)
                    != null ? lightValueError(spec, "r", r)
                    : lightValueError(spec, "g", g) != null ? lightValueError(spec, "g", g)
                    : lightValueError(spec, "b", b) != null ? lightValueError(spec, "b", b)
                    : lightValueError(spec, "brightness", brightness);
            if (valueError != null) {
                return AgentResult.fail("light", deviceId, ERR_INVALID_VALUE, valueError);
            }
            if (mode != null && !Set.of("solid", "blink", "breathe", "rainbow", "chase").contains(mode)) {
                return AgentResult.fail("light", deviceId, ERR_INVALID_VALUE, "不支持的 RGB mode");
            }
            var captured = rgbControl.capture(() -> fromDispatch("light", deviceId, dispatcher.dispatch(deviceId,
                    AgentProfileService.ACTION_LIGHT_ON, summary)));
            var response = captured.result();
            if (response.ok() && captured.token() != null) {
                var detail = new LinkedHashMap<>(response.detail());
                detail.put("lightToken", captured.token());
                return AgentResult.ok("light", deviceId, detail);
            }
            return response;
        });
        audit(entry, deviceId, "light", result, summary);
        return result;
    }

    /** 关闭 RGB 指示灯。确认点：终端确认 feedback.rgb.off。 */
    public AgentResult lightOff(String entry, String deviceId) {
        AgentResult result = execute("light_off", deviceId, AgentProfileService.ACTION_LIGHT_OFF, () ->
                fromDispatch("light_off", deviceId, dispatcher.dispatch(deviceId,
                        AgentProfileService.ACTION_LIGHT_OFF, Map.of())));
        audit(entry, deviceId, "light_off", result, Map.of());
        return result;
    }

    public AgentResult lightOffIfCurrent(String entry, String deviceId, String token) {
        return execute("light_off", deviceId, AgentProfileService.ACTION_LIGHT_OFF, () ->
                rgbControl.ifCurrent(deviceId, token,
                        () -> fromDispatch("light_off", deviceId, dispatcher.dispatch(deviceId,
                                AgentProfileService.ACTION_LIGHT_OFF, Map.of())),
                        () -> AgentResult.ok("light_off", deviceId, Map.of("confirmation", "cleanup_skipped_replaced"))));
    }

    public AgentResult setLightFrame(String entry, String deviceId, Map<String, Object> frame) {
        var result = execute("light_frame", deviceId, "feedback.rgb.frame.set", () ->
                fromDispatch("light_frame", deviceId, dispatcher.dispatch(deviceId, "feedback.rgb.frame.set", frame)));
        audit(entry, deviceId, "light_frame", result, Map.of("pixels", ((List<?>) frame.get("pixels")).size()));
        return result;
    }

    public AgentResult stopLightSequence(String entry, String deviceId, String endAction) {
        var result = execute("light_sequence_stop", deviceId, "feedback.rgb.sequence.stop", () ->
                fromDispatch("light_sequence_stop", deviceId, dispatcher.dispatch(deviceId,
                        "feedback.rgb.sequence.stop", Map.of("end_action", endAction))));
        audit(entry, deviceId, "light_sequence_stop", result, Map.of("end_action", endAction));
        return result;
    }

    public AgentResult playLightSequence(String entry, String deviceId, Map<String, Object> sequence) {
        var result = execute("light_sequence", deviceId, "feedback.rgb.sequence.play", () ->
                fromDispatch("light_sequence", deviceId, dispatcher.dispatch(deviceId,
                        "feedback.rgb.sequence.play", sequence)));
        audit(entry, deviceId, "light_sequence", result, Map.of("frames", ((List<?>) sequence.get("frames")).size()));
        return result;
    }

    /** Account-scoped system controls using the same dispatcher as the debug console. */
    public AgentResult setVolume(String entry, String deviceId, Integer value) {
        return setPercent(entry, deviceId, "set_volume", "system.volume.set", value);
    }

    public AgentResult setBrightness(String entry, String deviceId, Integer value) {
        return setPercent(entry, deviceId, "set_brightness", "system.brightness.set", value);
    }

    private AgentResult setPercent(String entry, String deviceId, String operation, String action, Integer value) {
        AgentResult result = execute(operation, deviceId, action, () -> {
            if (value == null || value < 0 || value > 100) {
                return AgentResult.fail(operation, deviceId, ERR_INVALID_VALUE, "value 必须是 0～100 的整数");
            }
            return fromDispatch(operation, deviceId, dispatcher.dispatch(deviceId, action, Map.of("value", value)));
        });
        audit(entry, deviceId, operation, result, java.util.Collections.singletonMap("value", value));
        return result;
    }

    /** Replace the screen with an ordinary waiting page; never reset business configuration. */
    public AgentResult showIdle(String entry, String deviceId) {
        AgentResult result = execute("show_idle", deviceId, "ui.show", () -> {
            Map<String, Object> section = Map.of("sectionId", "agent-idle", "sectionType", "text_section",
                    "fields", Map.of("title", "提示", "text", "等待下一次操作"));
            AgentResult dispatched = fromDispatch("show_idle", deviceId, dispatcher.publishView(deviceId,
                    new DebugViewRequest("section", section, agentRule(deviceId), null, null, null)));
            if (dispatched.ok()) screenOwnership.clear(deviceId);
            return dispatched;
        });
        audit(entry, deviceId, "show_idle", result, Map.of());
        return result;
    }

    // ── 屏幕三类 ────────────────────────────────────────────────────────────

    /** 渲染简单页面：Section 类型 + 字段 → display.section.set。确认点：终端确认显示。 */
    public AgentResult showPage(String entry, String deviceId, String sectionType,
                                Map<String, Object> fields, String sceneId) {
        return showPage(entry, deviceId, sectionType, fields, sceneId, null, null);
    }

    public AgentResult showPage(String entry, String deviceId, String sectionType,
                               Map<String, Object> fields, String sceneId, String pageId, String backPageId) {
        Map<String, Object> summary = Map.of("sectionType", sectionType == null ? "" : sectionType);
        AgentResult result = execute("show_page", deviceId, "ui.show", () -> {
            if (sectionType == null || sectionType.isBlank()) {
                return AgentResult.fail("show_page", deviceId, ERR_INVALID_VALUE, "sectionType 不能为空");
            }
            if (fields == null) {
                return AgentResult.fail("show_page", deviceId, ERR_INVALID_VALUE, "fields 必须是对象");
            }
            if ("menu_section".equals(sectionType)) return AgentResult.fail("show_page", deviceId,
                    ERR_INVALID_VALUE, "菜单选择请创建 menu_select 工作流并 enable；普通 show_content 不创建选择处理器");
            if (sceneId != null) return AgentResult.fail("show_page", deviceId, ERR_INVALID_VALUE, "sceneId 由平台场景管理，不接受调用方指定");
            Map<String, Object> section = new LinkedHashMap<>();
            section.put("sectionId", "agent-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8));
            section.put("sectionType", sectionType);
            section.put("fields", fields);
            if (pageId != null) section.put("pageId", pageId);
            if (backPageId != null) section.put("backPageId", backPageId);
            PlatformRequestDispatcher.Result dispatched = dispatcher.publishView(deviceId,
                    new DebugViewRequest("section", section, agentRule(deviceId), null, null, null));
            AgentResult agentResult = fromDispatch("show_page", deviceId, dispatched);
            if (agentResult.ok()) {
                // 与调试台一致：人工/外部视图接管屏幕，业务屏幕归属作废（调试台 §publishView 同款处理）。
                screenOwnership.clear(deviceId);
            }
            return agentResult;
        });
        audit(entry, deviceId, "show_page", result, summary);
        return result;
    }

    /** 显示一张图片：查询屏幕 → 适配不透明 PNG → 分块确认 → 等待 displayed。 */
    public AgentResult showImage(String entry, String deviceId, byte[] image, String sourceDescription) {
        Map<String, Object> summary = Map.of("bytes", image == null ? 0 : image.length);
        AgentResult result = execute("show_image", deviceId, "image.show", () -> {
            PlatformRequestService.Outcome outcome;
            try { outcome = display.showImage(deviceId, image, agentRule(deviceId), false).get(90, java.util.concurrent.TimeUnit.SECONDS); }
            catch (Exception failure) { return AgentResult.fail("show_image", deviceId, ERR_INTERNAL, failure.getMessage()); }
            if (!outcome.ok()) return AgentResult.fail("show_image", deviceId, normalize(outcome.error()), outcome.error());
            screenOwnership.clear(deviceId);
            return AgentResult.ok("show_image", deviceId, Map.of("state", "displayed"));
        });
        audit(entry, deviceId, "show_image", result, summary);
        return result;
    }

    public AgentResult showMaterial(String entry, String deviceId, String resourceId) {
        AgentResult result = execute("show_material", deviceId, "display.resource.show", () -> {
            var input = materials.resolve(new com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Catalog(resourceId, null, Map.of()),
                    "image", false);
            var detail = new LinkedHashMap<>(materialPlayer.show(deviceId, input, agentRule(deviceId)));
            detail.put("confirmation", "displayed");
            screenOwnership.clear(deviceId);
            return AgentResult.ok("show_material", deviceId, detail);
        });
        audit(entry, deviceId, "show_material", result, Map.of("resourceId", resourceId));
        return result;
    }

    public AgentResult playMaterial(String entry, String deviceId, String resourceId) {
        if (devices.ownsDevice(deviceId)) {
            try {
                var candidate = materials.resolve(new com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Catalog(
                        resourceId, null, Map.of()), "pcm_s16le", false);
                materials.assertReady(deviceId, candidate);
                signalPlaybackReplacement(deviceId);
            } catch (IllegalArgumentException unavailable) { /* Revalidate and return the normal operation error below. */ }
        }
        String client = com.zwbd.agentnexus.sdui.scene.TerminalSceneService.clientId();
        String session = null;
        AgentResult result = execute("play_material", deviceId, "audio.resource.play", () -> {
            if (audioStreams.directionOf(deviceId) == com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.UPLINK)
                return AgentResult.fail("play_material", deviceId, ERR_AUDIO_BUSY, "设备已有活动音频");
            var input = materials.resolve(new com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Catalog(resourceId, null, Map.of()),
                    "pcm_s16le", false);
            materials.assertReady(deviceId, input);
            var played = materialPlayback.start(deviceId, String.valueOf(input.frozen().get("sha256")),
                    ((Number) input.frozen().get("size")).longValue(), client, session);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("resourceId", resourceId);
            detail.put("playbackId", played.requestId());
            detail.put("state", played.state());
            boolean rejected = !played.accepted() && "failed".equals(played.state());
            detail.put("confirmation", played.accepted() ? "accepted" : rejected ? "rejected" : "unknown");
            return new AgentResult(played.accepted(), "play_material", deviceId,
                    played.accepted() ? null : played.error(), played.accepted() ? null
                            : rejected ? "终端拒绝播放："+played.error() : "播放开始状态未确认，请查询或停止本次播放", detail);
        });
        audit(entry, deviceId, "play_material", result, Map.of("resourceId", resourceId));
        return result;
    }

    public AgentResult stopMatchingMaterial(String deviceId, String resourceId) {
        String client=com.zwbd.agentnexus.sdui.scene.TerminalSceneService.clientId();
        String session=null;
        return execute("toggle_material",deviceId,"audio.resource.stop",() -> {
            var input=materials.resolve(new com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Catalog(resourceId,null,Map.of()),"pcm_s16le",false);
            boolean matching;
            try { matching=materialPlayback.isPlayingMaterial(deviceId,String.valueOf(input.frozen().get("sha256")),client,session); }
            catch (IllegalStateException e) { return AgentResult.fail("toggle_material",deviceId,"playback_state_unknown",e.getMessage()); }
            if (!matching) return AgentResult.ok("toggle_material",deviceId,Map.of("matched",false));
            var stopped=materialPlayback.stopCurrent(deviceId,client,session);
            boolean confirmed=stopped.confirmed() && "stopped".equals(stopped.state());
            return new AgentResult(confirmed,"toggle_material",deviceId,confirmed?null:"stop_unconfirmed",
                    confirmed?null:"停止状态未确认",Map.of("matched",true,"state",stopped.state(),"confirmation",confirmed?"stopped":"unknown"));
        },true);
    }

    public AgentResult stopCurrentMaterial(String entry, String deviceId) {
        String client = com.zwbd.agentnexus.sdui.scene.TerminalSceneService.clientId();
        String session = null;
        var result=execute("stop_current_material",deviceId,"audio.resource.stop",() -> {
            var stopped=materialPlayback.stopCurrent(deviceId,client,session);
            boolean confirmed=stopped.confirmed() && java.util.Set.of("idle","stopped").contains(stopped.state());
            return new AgentResult(confirmed,"stop_current_material",deviceId,confirmed?null:"stop_unconfirmed",
                    confirmed?null:"停止状态未确认，不继续切歌",Map.of("state",stopped.state(),"confirmation",confirmed?"stopped_or_idle":"unknown"));
        },true);
        audit(entry,deviceId,"stop_current_material",result,Map.of());
        return result;
    }

    public AgentResult controlMaterialPlayback(String entry, String deviceId, String playbackId, boolean stop) {
        String operation = stop ? "stop_material_audio" : "get_material_playback";
        String client = com.zwbd.agentnexus.sdui.scene.TerminalSceneService.clientId();
        String session = null;
        AgentResult result = execute(operation, deviceId, stop ? "audio.resource.stop" : "audio.resource.play", () -> {
            if (!stop) return AgentResult.ok(operation, deviceId, materialPlayback.status(deviceId, playbackId, client, session));
            var stopped = materialPlayback.stop(deviceId, playbackId, client, session);
            var detail = new LinkedHashMap<String, Object>();
            detail.put("playbackId", playbackId);
            detail.put("state", stopped.state());
            boolean confirmed = stopped.confirmed() && "stopped".equals(stopped.state());
            return new AgentResult(confirmed, operation, deviceId, confirmed ? null : "stop_unconfirmed",
                    confirmed ? null : "停止状态未确认，保留音频占用保护", detail);
        }, true);
        audit(entry, deviceId, operation, result, Map.of("playbackId", playbackId));
        return result;
    }

    private com.zwbd.agentnexus.sdui.resource.creation.CanvasExecutionService canvasExecution;
    private com.zwbd.agentnexus.sdui.resource.creation.CreationExecutionService creations;

    @org.springframework.beans.factory.annotation.Autowired
    public void setCreationExecution(com.zwbd.agentnexus.sdui.resource.creation.CanvasExecutionService canvas,
            com.zwbd.agentnexus.sdui.resource.creation.CreationExecutionService creations) {
        this.canvasExecution = canvas; this.creations = creations;
    }

    public AgentResult useCreation(String entry, String device, String id, String kind, Map<String, Object> overrides, Runnable checkpoint) {
        var resolved = creations.resolve(id, kind, overrides);
        var result = execute("use_creation", device, kind.equals("canvas") ? "canvas.play" : "feedback.rgb.sequence.play", () -> {
            var response = creations.execute(device, resolved, agentRule(device), checkpoint);
            return new AgentResult(response.ok(), "use_creation", device, response.error(),
                    response.ok() ? null : String.valueOf(response.detail().get("reason")), response.detail());
        });
        if (result.ok() && kind.equals("canvas")) screenOwnership.clear(device);
        audit(entry, device, "use_creation", result, resolved.reference());
        return result;
    }

    public AgentResult drawCanvas(String entry, String deviceId, Map<String, Object> input, boolean preview) {
        String operation = preview ? "preview_canvas" : "draw_canvas";
        AgentResult result;
        if (preview) {
            if (!devices.ownsDevice(deviceId)) result = AgentResult.fail(operation, deviceId, ERR_DEVICE_NOT_FOUND, "设备不存在或不属于当前账号");
            else {
                try { result = renderCanvas(operation, deviceId, input, true); }
                catch (AgentCanvasRenderer.RenderFailure e) { result = AgentResult.fail(operation, deviceId, e.code, e.getMessage()); }
                catch (IllegalArgumentException e) { result = AgentResult.fail(operation, deviceId, ERR_INVALID_VALUE, e.getMessage()); }
                catch (RuntimeException e) { log.warn("Canvas 预览失败", e); result = AgentResult.fail(operation, deviceId, ERR_INTERNAL, "Canvas 预览失败"); }
            }
        } else result = execute(operation, deviceId, "canvas.play", () -> renderCanvas(operation, deviceId, input, false));
        audit(entry, deviceId, operation, result, Map.of("preview", preview));
        return result;
    }

    private AgentResult renderCanvas(String operation, String deviceId, Map<String, Object> input, boolean preview) {
        if (preview) return AgentResult.ok(operation, deviceId, canvasExecution.prepare(deviceId, input, true).detail(true));
        var result = canvasExecution.execute(deviceId, input, agentRule(deviceId), () -> { });
        if (result.ok()) screenOwnership.clear(deviceId);
        return new AgentResult(result.ok(), operation, deviceId, result.error(),
                result.ok() ? null : String.valueOf(result.detail().get("reason")), result.detail());
    }

    // ── 共享骨架 ────────────────────────────────────────────────────────────

    /**
     * 操作公共前置：归属校验 → 在线校验 → 能力门禁（当前协商 Schema）。
     *
     * @param capability 能力包装名（audio.play / ui.show / image.show / canvas.play）或终端动作名
     */
    private AgentResult execute(String operation, String deviceId, String capability,
                                java.util.function.Supplier<AgentResult> body) {
        return execute(operation, deviceId, capability, body, false);
    }

    private AgentResult execute(String operation, String deviceId, String capability,
                                java.util.function.Supplier<AgentResult> body, boolean audioControl) {
        if (java.util.Set.of("audio.play", "audio.resource.play").contains(capability)
                && devices.ownsDevice(deviceId)
                && audioStreams.directionOf(deviceId) == com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.UPLINK)
            return AgentResult.fail(operation, deviceId, ERR_AUDIO_BUSY, "设备正在录音");
        if (sceneRegistry != null) {
            if (!devices.ownsDevice(deviceId)) return AgentResult.fail(operation, deviceId, ERR_DEVICE_NOT_FOUND, "设备不存在或不属于当前账号");
            String client = com.zwbd.agentnexus.sdui.scene.TerminalSceneService.clientId();
            String sessionId = null;
            String owner = GlobalContext.getUserId();
            long expiresAt = System.currentTimeMillis() + 30_000;
            try {
                return sceneTasks.submit(deviceId, "agent.operation", () -> sceneTenant.callWith(deviceId, () -> {
                    if (System.currentTimeMillis() >= expiresAt) return AgentResult.fail(operation, deviceId, ERR_TIMEOUT, "请求排队超时");
                    if (!owner.equals(GlobalContext.getUserId())) return AgentResult.fail(operation, deviceId, ERR_DEVICE_NOT_FOUND, "设备归属已变化");
                    try {
                        if (capability.startsWith("feedback.rgb.")) return sceneService.lightPresentation(deviceId,
                                () -> dispatcher.ordinaryOperation(() -> executeAdmitted(operation, deviceId, capability, body)));
                        if (audioControl) return sceneService.presentationControl(deviceId,
                                () -> dispatcher.ordinaryOperation(() -> executeAdmitted(operation, deviceId, capability, body)));
                        return sceneService.deviceOperation(deviceId,
                                java.util.Set.of("ui.show", "image.show", "canvas.play", "display.resource.show").contains(capability),
                                () -> dispatcher.ordinaryOperation(() -> executeAdmitted(operation, deviceId, capability, body)));
                    } catch (com.zwbd.agentnexus.sdui.scene.TerminalSceneService.SceneFailure failure) {
                        return AgentResult.fail(operation, deviceId, failure.code, failure.getMessage());
                    }
                })).get(180, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt(); return AgentResult.fail(operation, deviceId, "interrupted", "请求已中断");
            } catch (java.util.concurrent.TimeoutException e) {
                return AgentResult.fail(operation, deviceId, ERR_TIMEOUT, "操作超时，请查询场景状态");
            } catch (java.util.concurrent.ExecutionException e) {
                if (e.getCause() instanceof java.util.concurrent.RejectedExecutionException)
                    return AgentResult.fail(operation, deviceId, "queue_full", "设备任务队列已满，请稍后重试");
                log.warn("Agent 场景操作失败: device={}, op={}", deviceId, operation, e.getCause());
                return AgentResult.fail(operation, deviceId, ERR_INTERNAL, "平台内部处理失败");
            }
        }
        return executeAdmitted(operation, deviceId, capability, body);
    }

    private AgentResult executeAdmitted(String operation, String deviceId, String capability,
                                java.util.function.Supplier<AgentResult> body) {
        if (deviceId == null || deviceId.isBlank() || !devices.ownsDevice(deviceId)) {
            return AgentResult.fail(operation, deviceId, ERR_DEVICE_NOT_FOUND,
                    "设备不存在或不属于当前账号");
        }
        if (!capabilities.online(deviceId)) {
            return AgentResult.fail(operation, deviceId, ERR_DEVICE_OFFLINE, "设备当前离线");
        }
        CapabilitySchemaV2 schema = capabilities.schemaOf(deviceId).orElse(null);
        if (schema == null) {
            return AgentResult.fail(operation, deviceId, ERR_CAPABILITY_NOT_SYNCED,
                    "设备能力 Schema 尚未同步完成");
        }
        boolean supported = CapabilityPackaging.supports(V2CapabilityProjection.from(schema), capability)
                || schema.action(capability) != null;
        if (!supported) {
            return AgentResult.fail(operation, deviceId, ERR_UNSUPPORTED,
                    "设备未声明该操作所需能力（" + capability + "）");
        }
        try {
            return body.get();
        } catch (AgentCanvasRenderer.RenderFailure failure) {
            return AgentResult.fail(operation, deviceId, failure.code, failure.getMessage());
        } catch (IllegalArgumentException failure) {
            return AgentResult.fail(operation, deviceId, ERR_INVALID_VALUE, failure.getMessage());
        } catch (RuntimeException failure) {
            log.warn("Agent 操作失败: device={}, op={}", deviceId, operation, failure);
            return AgentResult.fail(operation, deviceId, ERR_INTERNAL, "平台内部处理失败，请查看服务端日志");
        }
    }

    /** Release an old PCM producer before the replacement waits for the device lane. */
    public void signalPlaybackReplacement(String deviceId) {
        if (!devices.ownsDevice(deviceId) || !capabilities.online(deviceId)
                || capabilities.schemaOf(deviceId).isEmpty()) return;
        dispatcher.signalAudioReplacement(deviceId);
    }

    private AgentResult audioBusyCheck(String operation, String deviceId) {
        return audioStreams.directionOf(deviceId) == com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.UPLINK
                ? AgentResult.fail(operation, deviceId, ERR_AUDIO_BUSY, "设备已有活动音频会话")
                : null;
    }

    private AgentResult fromAudio(String operation, String deviceId, DebugOperations.AudioUploadResult result) {
        return result.ok()
                ? AgentResult.ok(operation, deviceId,
                        Map.of("bytesSent", result.bytesSent(), "framesSent", result.framesSent()))
                : new AgentResult(false, operation, deviceId, normalize(result.errorCode()), result.error(),
                        Map.of("bytesSent", result.bytesSent(), "framesSent", result.framesSent()));
    }

    private AgentResult fromDispatch(String operation, String deviceId,
                                     PlatformRequestDispatcher.Result result) {
        if (result.ok()) {
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("requestId", result.requestId());
            detail.put("name", result.name());
            return AgentResult.ok(operation, deviceId, detail);
        }
        String reason = result.extra() != null && result.extra().get("reason") != null
                ? String.valueOf(result.extra().get("reason")) : result.error();
        return AgentResult.fail(operation, deviceId, normalize(result.error()), reason);
    }

    /** 协议错误名与 Agent 错误名对齐：not_connected → device_offline，其余原样透传。 */
    private String normalize(String error) {
        if (error == null || error.isBlank()) {
            return ERR_INTERNAL;
        }
        return ProtocolErrors.NOT_CONNECTED.equals(error) ? ERR_DEVICE_OFFLINE : error;
    }

    /** 上传音频 → 下行 PCM：WAV 且已是终端唯一支持的组合（22050/mono/s16）时直取，其余经 ffmpeg。 */
    private byte[] decodePcm(byte[] audio) {
        WavPcm.Payload wav = WavPcm.extract(audio);
        if (wav.wav() && !wav.isEmpty() && wav.sampleRate() == 22050
                && wav.channels() == 1 && wav.bitsPerSample() == 16) {
            return wav.pcm();
        }
        return audioConversion.decodeToPcm(audio, 22050);
    }

    private PlatformRequestService.Outcome await(CompletableFuture<PlatformRequestService.Outcome> future) {
        try {
            return future.join();
        } catch (java.util.concurrent.CompletionException e) {
            return PlatformRequestService.Outcome.failure(ERR_INTERNAL);
        }
    }

    private String lightValueError(CapabilitySchemaV2.ActionSpec spec, String name, Integer value) {
        if (value == null) {
            return name + " 为必填整数";
        }
        int min = spec != null && spec.param(name) != null && spec.param(name).min() != null
                ? spec.param(name).min() : 0;
        int max = spec != null && spec.param(name) != null && spec.param(name).max() != null
                ? spec.param(name).max() : ("brightness".equals(name) ? 100 : 255);
        if (value < min || value > max) {
            return name + " 必须在 " + min + "～" + max + " 之间";
        }
        return null;
    }

    // ── 审计（§3.6：时间、账号、目标设备、操作名称、结果及失败原因；参数记摘要）──

    private void audit(String entry, String deviceId, String operation, AgentResult result,
                       Map<String, Object> paramsSummary) {
        try {
            AgentAccessLogEntity entity = new AgentAccessLogEntity();
            entity.setDeviceId(deviceId);
            entity.setOperation(operation);
            entity.setEntry(entry == null ? "http" : entry);
            entity.setOk(result.ok());
            entity.setError(result.error());
            entity.setReason(result.reason());
            entity.setParamsSummary(toJson(paramsSummary));
            accessLog.save(entity);
        } catch (RuntimeException failure) {
            // 审计失败不阻断操作返回（§3.6 只要求"保存简单调用日志"）。
            log.warn("Agent 审计日志写入失败: device={}, op={}, error={}", deviceId, operation,
                    failure.toString());
        }
    }

    private String toJson(Map<String, Object> paramsSummary) {
        try {
            return objectMapper.writeValueAsString(paramsSummary);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            return String.valueOf(paramsSummary);
        }
    }

    private String abbreviate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() <= 100 ? text : text.substring(0, 100) + "…";
    }
}
