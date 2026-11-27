package com.zwbd.agentnexus.sdui.v2.debug;

import com.zwbd.agentnexus.sdui.v2.audio.AudioCommandService;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import com.zwbd.agentnexus.sdui.v2.display.DisplaySessionService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.system.SystemCommandService;
import com.zwbd.agentnexus.sdui.v2.resource.SdEventAwaiter;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 平台内部的设备下行适配器，不是 HTTP 调试命令目录或原始命令直发入口。
 *
 * <p>调试面板与工作流走的是<b>同一条出站路径</b>（{@code PlatformRequestService}）与同一套状态机
 * （显示会话、音频流方向、系统期望值）。差别只有"谁决定动作"：调试是人选的，业务是工作流算出来的。
 * 如果调试另开一条捷径，就会出现"调试能通、业务失败"这种最难排查的情况。</p>
 *
 * <p>HTTP 调试请求必须先经过 DebugOperationCatalog 的独立用例和参数门禁。
 * 下述原始命令规则仅供平台内部调用。动作可达性按设备能力 Schema 判定：Schema 已声明该动作时要求 {@code usableIn} 含
 * {@code request}；Schema 未声明时放行但在结果里标注 {@code declared=false}，便于在终端固件尚未
 * 声明能力时仍能调试底层通道。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PlatformRequestDispatcher {



    private final PlatformRequestService requests;
    private final DisplayCommandService display;
    private final PrimaryViewPublisher primaryView;
    private final AudioCommandService audio;
    private final SystemCommandService system;
    private final BusinessConfigService business;
    private final CapabilityQueryService capabilities;
    private final CapabilityRegistryV2 capabilityRegistry;
    private final DisplaySessionService displaySessions;
    private final DebugRequestJournal hub;
    private SdEventAwaiter sdEvents;
    private com.zwbd.agentnexus.sdui.v2.resource.SdCommandService correlatedCommands;

    @org.springframework.beans.factory.annotation.Autowired
    public void setCorrelatedCommands(com.zwbd.agentnexus.sdui.v2.resource.SdCommandService commands) {
        this.correlatedCommands = commands;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public void setSdEventAwaiter(SdEventAwaiter awaiter) { this.sdEvents = awaiter; }

    private static final ThreadLocal<Boolean> ORDINARY = new ThreadLocal<>();
    private com.zwbd.agentnexus.sdui.v2.audio.AudioOperationControl audioControl;

    @org.springframework.beans.factory.annotation.Autowired
    public void setAudioControl(com.zwbd.agentnexus.sdui.v2.audio.AudioOperationControl control) { this.audioControl = control; }

    public <T> T ordinaryOperation(java.util.function.Supplier<T> operation) {
        Boolean previous = ORDINARY.get(); ORDINARY.set(true);
        try { return operation.get(); }
        finally { if (previous == null) ORDINARY.remove(); else ORDINARY.set(previous); }
    }

    public void signalAudioReplacement(String deviceId) {
        if (Boolean.TRUE.equals(ORDINARY.get()) || audioControl == null || !capabilities.online(deviceId)
                || capabilities.device(deviceId).isEmpty()
                || streams != null && streams.directionOf(deviceId) == com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.UPLINK) return;
        audioControl.interrupt(deviceId);
    }

    public Object audioVersion(String deviceId) { return audioControl == null ? null : audioControl.version(deviceId); }
    public boolean audioCurrent(String deviceId, Object version) { return audioControl == null || audioControl.current(deviceId, version); }

    private com.zwbd.agentnexus.sdui.scene.TerminalSceneService pages;
    private com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry pageRegistry;
    private com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor deviceTasks;
    private com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenant;
    private com.zwbd.agentnexus.sdui.orchestration.runtime.FlowRuntimeService flows;
    private com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService streams;

    @org.springframework.beans.factory.annotation.Autowired
    public void setPageRuntime(@org.springframework.context.annotation.Lazy com.zwbd.agentnexus.sdui.scene.TerminalSceneService pages,
            com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry registry,
            com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor tasks,
            com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenant,
            @org.springframework.context.annotation.Lazy com.zwbd.agentnexus.sdui.orchestration.runtime.FlowRuntimeService flows,
            com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService streams) {
        this.pages = pages; this.pageRegistry = registry; this.deviceTasks = tasks;
        this.tenant = tenant; this.flows = flows; this.streams = streams;
    }

    public <T> T onDevice(String deviceId, java.util.function.Supplier<T> action) {
        if (deviceTasks == null) return action.get();
        String owner = com.zwbd.agentnexus.common.web.GlobalContext.getUserId();
        boolean ordinary = Boolean.TRUE.equals(ORDINARY.get());
        try {
            return deviceTasks.submit(deviceId, "debug.operation", () -> tenant.callWith(deviceId, () -> {
                if (!java.util.Objects.equals(owner, com.zwbd.agentnexus.common.web.GlobalContext.getUserId()))
                    throw new IllegalArgumentException("设备归属已变化");
                return ordinary ? ordinaryOperation(action) : action.get();
            })).get(180, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("调试操作已中断", e);
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            while (cause instanceof java.util.concurrent.CompletionException && cause.getCause() != null)
                cause = cause.getCause();
            if (cause instanceof IllegalArgumentException invalid) throw invalid;
            if (cause instanceof IllegalStateException unavailable) throw unavailable;
            throw new IllegalStateException("调试操作未完成", e);
        } catch (java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("调试操作未完成", e);
        }
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.zwbd.agentnexus.sdui.resource.device.SdOperationQueue sdQueue;

    private <T> T directView(String deviceId, java.util.function.Supplier<T> action) {
        return pageRegistry == null || Boolean.TRUE.equals(ORDINARY.get()) ? action.get() : pageRegistry.switching(deviceId, action);
    }

    private void uiAccepted(String deviceId, Result result) {
        if (pages != null && !Boolean.TRUE.equals(ORDINARY.get())) pages.finishTemporary(deviceId, result.ok(), 10);
    }

    /** Stop the old platform producer before a new start; the terminal replaces playback directly. */
    public PlatformRequestService.Outcome replaceAudio(String deviceId) {
        if (streams != null && streams.directionOf(deviceId) == com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.UPLINK)
            return PlatformRequestService.Outcome.failure("busy");
        return PlatformRequestService.Outcome.success();
    }

    /** 一次调试请求的结果。{@code extra} 承载服务侧的附加信息（如期望系统状态）。 */
    public record Result(String requestId, String name, boolean ok, String error,
                         boolean declared, boolean reachable, Map<String, Object> extra) {}

    /**
     * 下达一次 v2 请求。
     *
     * @param name   v2 请求名，取值见 {@code V2Names}
     * @param params 请求参数
     */
    public Result dispatch(String deviceId, String name, Map<String, Object> params) {
        if ((V2Names.AUDIO_START.equals(name) || V2Names.AUDIO_CAPTURE_START.equals(name)) && streams != null
                && streams.directionOf(deviceId) == com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.UPLINK) {
            return failure(UUID.randomUUID().toString(), name, "busy", "设备正在录音");
        }
        if (V2Names.AUDIO_START.equals(name)) {
            var spec = capabilities.schemaOf(deviceId).map(schema -> schema.action(name)).orElse(null);
            if (spec == null || spec.usableInRequest()) signalAudioReplacement(deviceId);
        }
        return onDevice(deviceId, () -> {
            boolean display = V2Names.DISPLAY_SECTION_SET.equals(name) || V2Names.DISPLAY_IMAGE_BEGIN.equals(name)
                    || V2Names.DISPLAY_CANVAS_OPEN.equals(name);
            if (display && pages != null && !Boolean.TRUE.equals(ORDINARY.get())) pages.prepareDebugView(deviceId);
            Result result = directView(deviceId, () -> dispatchInternal(deviceId, name, params));
            if (V2Names.DISPLAY_SECTION_SET.equals(name) || V2Names.DISPLAY_IMAGE_BEGIN.equals(name)
                    || V2Names.DISPLAY_CANVAS_OPEN.equals(name)) uiAccepted(deviceId, result);
            return result;
        });
    }

    /** Only called with a validated platform debug operation; raw dispatch remains internal to platform services. */
    Result dispatchOperation(String deviceId, DebugOperationCatalog.Definition definition, Map<String, Object> params) {
        String operation = definition.operation().name();
        String command = definition.command();
        String requestId = UUID.randomUUID().toString();
        Result wire = execute(deviceId, requestId, command,
                "debug.playback.stop".equals(operation) ? Map.of("immediate", true) : params);
        Result result = new Result(requestId, operation, wire.ok(), wire.error(), wire.declared(),
                wire.reachable(), wire.extra());
        recordDebug(deviceId, journalEntry(requestId, operation, params, result));
        return result;
    }

    /** Desired-state recording control, called inside the owner-scoped serialized device task. */
    Result setRecording(String deviceId, DebugOperationCatalog.Definition definition, boolean active) {
        String requestId = UUID.randomUUID().toString();
        Result wire;
        boolean recording = streams.directionOf(deviceId) == com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.UPLINK;
        if (!capabilities.online(deviceId)) {
            wire = failure(requestId, definition.operation().name(), ProtocolErrors.NOT_CONNECTED, "device is offline");
        } else if (recording == active) {
            wire = new Result(requestId, definition.operation().name(), true, null, true, true, Map.of("unchanged", true));
        } else {
            wire = execute(deviceId, requestId, active ? V2Names.AUDIO_CAPTURE_START : V2Names.AUDIO_CAPTURE_STOP, Map.of());
        }
        Result result = new Result(requestId, definition.operation().name(), wire.ok(), wire.error(),
                wire.declared(), wire.reachable(), wire.extra());
        recordDebug(deviceId, journalEntry(requestId, result.name(), Map.of("active", active), result));
        return result;
    }

    private void recordDebug(String deviceId, DebugJournalEntry entry) {
        if (!Boolean.TRUE.equals(ORDINARY.get())) hub.record(deviceId, entry);
    }

    private Result dispatchInternal(String deviceId, String name, Map<String, Object> params) {
        Map<String, Object> safeParams = params == null ? Map.of() : params;
        String requestId = UUID.randomUUID().toString();

        Result result = execute(deviceId, requestId, name, safeParams);
        recordDebug(deviceId, journalEntry(requestId, name, safeParams, result));
        return result;
    }

    public boolean sendDownlinkAudio(String deviceId, byte[] pcm, Object version) {
        return audio.sendDownlinkAudio(deviceId, pcm, version);
    }

    public PlatformRequestService.Outcome finishDownlinkAudio(String deviceId, Object producer) {
        return await(audio.stopDownlink(deviceId, false, producer));
    }

    public void abortDownlinkAudio(String deviceId, String reason, Object producer) {
        audio.abortDownlink(deviceId, reason, producer);
    }

    private Result execute(String deviceId, String requestId, String name, Map<String, Object> params) {
        if (name == null || name.isBlank()) {
            return failure(requestId, name, "invalid_value", "name is required");
        }
        if (V2Names.STORAGE_FORMAT.equals(name)) {
            if (!capabilities.online(deviceId)) {
                return failure(requestId, name, ProtocolErrors.NOT_CONNECTED, "device is offline");
            }
            if (!"erase_all".equals(params.get("confirm")) || params.size() != 1) {
                return failure(requestId, name, ProtocolErrors.INVALID_VALUE,
                        "storage.format 必须且只能携带 confirm=erase_all");
            }
            // Formatting is the recovery path for an unusable SD card. Do not gate it on
            // storage health or a successfully synchronized command schema; the terminal
            // still must be connected and return the explicit format result.
            String owner = com.zwbd.agentnexus.common.web.GlobalContext.getUserId();
            return sdQueue.submit(deviceId, () -> java.util.concurrent.CompletableFuture.completedFuture(
                    tenant.callWith(deviceId, () -> {
                        if (!java.util.Objects.equals(owner, com.zwbd.agentnexus.common.web.GlobalContext.getUserId()))
                            throw new IllegalArgumentException("设备归属已变化");
                        return executeStorageFormat(deviceId, requestId, false);
                    }))).join();
        }
        if (isManagedSdResourceAction(name)) {
            return failure(requestId, name, ProtocolErrors.UNSUPPORTED,
                    "SD resource commands are available through the resource management API");
        }
        if (!capabilities.online(deviceId)) {
            return failure(requestId, name, ProtocolErrors.NOT_CONNECTED, "device is offline");
        }

        CapabilitySchemaV2.ActionSpec spec = null;
        CapabilitySchemaV2 schema = capabilities.schemaOf(deviceId).orElse(null);
        if (schema != null) {
            spec = schema.action(name);
        }
        if (spec != null && !spec.usableInRequest()) {
            return new Result(requestId, name, false, ProtocolErrors.UNSUPPORTED,
                    true, false, Map.of("reason", "动作 " + name + " 未声明可用于平台请求（usableIn 不含 request）"));
        }
        boolean declared = spec != null;
        if (V2Names.DISPLAY_SECTION_SET.equals(name)) {
            String sectionError = sectionCapabilityError(deviceId, params.get("section"));
            if (sectionError != null) {
                return new Result(requestId, name, false, ProtocolErrors.UNSUPPORTED,
                        declared, false, Map.of("reason", sectionError));
            }
        }

        try {
            if (V2Names.DISPLAY_INFO_GET.equals(name) || V2Names.AUDIO_PLAYBACK_STATUS.equals(name)) {
                if (!params.isEmpty()) throw new IllegalArgumentException(name + " 不接受参数");
                var queried = correlatedCommands.execute(deviceId, name, null,
                        V2Names.DISPLAY_INFO_GET.equals(name) ? V2Names.DISPLAY_INFO_EVENT : V2Names.AUDIO_PLAYBACK_STATE,
                        null, 10_000).join();
                Map<String, Object> extra = new LinkedHashMap<>();
                if (queried.requestId() != null) extra.put("originRequestId", queried.requestId());
                if (queried.event() != null) extra.put(V2Names.DISPLAY_INFO_GET.equals(name) ? "displayInfo" : "playbackState", queried.event());
                return new Result(requestId, name, queried.completed(), queried.error(), declared, true, extra);
            }
            if (V2Names.AUDIO_START.equals(name)) {
                var stopped = replaceAudio(deviceId);
                if (!stopped.ok()) return new Result(requestId, name, false, stopped.error(), declared, true, Map.of("reason", "旧音频操作停止失败"));
            }
            CompletableFuture<PlatformRequestService.Outcome> pending = route(deviceId, name, params);
            if (pending == null) {
                return failure(requestId, name, ProtocolErrors.UNKNOWN_NAME, "no handler for request: " + name);
            }
            PlatformRequestService.Outcome outcome = await(pending);
            return new Result(requestId, name, outcome.ok(), outcome.error(), declared, true, Map.of());
        } catch (IllegalArgumentException e) {
            return failure(requestId, name, V2Names.DISPLAY_THEME_SET.equals(name) ? "invalid_config"
                    : ProtocolErrors.INVALID_VALUE, e.getMessage());
        } catch (RuntimeException e) {
            log.warn("调试请求失败: device={}, name={}", deviceId, name, e);
            return failure(requestId, name, "internal_error", String.valueOf(e.getMessage()));
        }
    }

    private Result executeStorageFormat(String deviceId, String requestId, boolean declared) {
        try {
            PlatformRequestService.PreparedRequest request = requests.prepare(deviceId, V2Names.STORAGE_FORMAT,
                    Map.of("confirm", "erase_all"), 30_000);
            var event = sdEvents.awaitFormatResult(deviceId, request.connectionGeneration(), request.requestId(), 120_000);
            request.dispatch();
            PlatformRequestService.Outcome response = await(request.result());
            if (!response.ok()) {
                sdEvents.cancelFormatResult(deviceId, request.connectionGeneration(), request.requestId());
                return new Result(requestId, V2Names.STORAGE_FORMAT, false, response.error(), declared, true, Map.of());
            }
            var result = event.join();
            String state = result.path("state").asText();
            if (result.path("request_id").isMissingNode()
                    || !request.requestId().equals(result.path("request_id").asText())
                    || !"complete".equals(state) && !"failed".equals(state)) {
                return failure(requestId, V2Names.STORAGE_FORMAT, "invalid_format_result",
                        "storage.format.result 缺少匹配 request_id 或有效终态");
            }
            if ("complete".equals(state)) {
                capabilityRegistry.markFailed(deviceId, "SD 卡已格式化，需重启终端后重新挂载和扫描");
                return new Result(requestId, V2Names.STORAGE_FORMAT, true, null, declared, true,
                        Map.of("state", "complete", "notice", "SD 卡格式化完成；终端 SD 功能暂不可用，请单独重启终端以重新挂载并扫描。"));
            }
            return new Result(requestId, V2Names.STORAGE_FORMAT, false,
                    result.path("error").asText("format_failed"), declared, true,
                    Map.of("state", state, "error", result.path("error").asText("format_failed")));
        } catch (RuntimeException e) {
            return failure(requestId, V2Names.STORAGE_FORMAT, "format_result_failed", String.valueOf(e.getMessage()));
        }
    }

    public static boolean isManagedSdResourceAction(String name) {
        return name != null && (name.startsWith("storage.") || name.startsWith("resource.")
                || name.startsWith("display.resource.") || name.startsWith("audio.resource."));
    }

    /** 按名称前缀路由到对应的状态化服务；未登记的名称走通用下发。 */
    private CompletableFuture<PlatformRequestService.Outcome> route(String deviceId, String name,
                                                                   Map<String, Object> params) {
        return switch (name) {
            case V2Names.SYSTEM_VOLUME_SET -> system.setVolume(deviceId, intParam(params, "value"));
            case V2Names.SYSTEM_BRIGHTNESS_SET -> system.setBrightness(deviceId, intParam(params, "value"));
            case V2Names.SYSTEM_REBOOT -> system.reboot(deviceId);
            case V2Names.STORAGE_FORMAT -> {
                if (!"erase_all".equals(params.get("confirm")) || params.size() != 1) {
                    throw new IllegalArgumentException("storage.format 必须且只能携带 confirm=erase_all");
                }
                PlatformRequestService.PreparedRequest request = requests.prepare(deviceId, name,
                        Map.of("confirm", "erase_all"), 30_000);
                var event = sdEvents.awaitFormatResult(deviceId, request.connectionGeneration(), request.requestId(), 120_000);
                request.dispatch();
                yield request.result().thenCompose(result -> {
                    if (!result.ok()) {
                        sdEvents.cancelFormatResult(deviceId, request.connectionGeneration(), request.requestId());
                        return CompletableFuture.completedFuture(result);
                    }
                    return event.thenApply(body -> "complete".equals(body.path("state").asText())
                            ? result : PlatformRequestService.Outcome.failure(body.path("error").asText("format_failed")));
                });
            }
            case V2Names.SYSTEM_PROVISIONING_START -> system.startProvisioning(deviceId);
            case V2Names.AUDIO_START -> audio.startDownlink(deviceId);
            case V2Names.AUDIO_STOP -> audio.stopDownlink(deviceId, Boolean.TRUE.equals(params.get("immediate")));
            // v2 没有 audio.abort（C4）：异常结束由平台侧状态收敛 + 终端断流超时处理
            case V2Names.DISPLAY_THEME_SET -> display.setTheme(deviceId, params);
            case V2Names.DISPLAY_SECTION_SET -> display.sendSection(deviceId, params.get("section"),
                    stringParam(params, DisplayCommandService.SCENE_ID_FIELD));
            case V2Names.DISPLAY_IMAGE_END -> display.endImage(deviceId);
            case V2Names.DISPLAY_CANVAS_CLOSE -> display.closeCanvas(deviceId);
            case V2Names.BUSINESS_TRIGGER -> business.trigger(deviceId, stringParam(params, "token"));
            case V2Names.BUSINESS_RESET -> business.reset(deviceId);
            case V2Names.STORAGE_STATUS_GET, V2Names.DISPLAY_RESOURCE_STATUS,
                    V2Names.AUDIO_RESOURCE_STOP, V2Names.AUDIO_RESOURCE_STATUS -> {
                if (!params.isEmpty()) {
                    throw new IllegalArgumentException(name + " 不接受参数");
                }
                // These commands reject a body field, including an empty object.
                yield requests.send(deviceId, name, null);
            }
            default -> requests.send(deviceId, name, params);
        };
    }

    // ── 主视图下发 ─────────────────────────────────────────────────────────

    /**
     * 下发主视图。v2 只有完整替换，没有增量 Patch——因此 {@code section} 模式始终是整段 Section。
     *
     * <p>Section 模式刻意走 {@link PrimaryViewPublisher} 而不是直接调 {@code DisplayCommandService}：
     * 平台需要记住"当前主视图是什么、上面生效的是哪个规则组"，{@code scenes.replace} 之后的重推要用它。
     * 调试域若另开一条捷径直接下发，平台侧的快照就会与设备实际显示的界面脱节，后续重推会使用过时快照。这与本类开篇
     * "调试与业务走同一条出站路径"的原则是同一条理由。</p>
     *
     * @param request typed view metadata; frame bytes are sent separately as application/octet-stream
     */
    public Result publishView(String deviceId, DebugViewRequest request) {
        return onDevice(deviceId, () -> {
            if (pages != null && !Boolean.TRUE.equals(ORDINARY.get())) pages.prepareDebugView(deviceId);
            Result result = directView(deviceId, () -> publishViewInternal(deviceId, request));
            uiAccepted(deviceId, result);
            return result;
        });
    }

    private Result publishViewInternal(String deviceId, DebugViewRequest request) {
        if (request == null) {
            return failure(UUID.randomUUID().toString(), "view", ProtocolErrors.INVALID_VALUE,
                    "view metadata is required");
        }
        String mode = request.mode();
        String requestId = UUID.randomUUID().toString();
        if (!capabilities.online(deviceId)) {
            return failure(requestId, "view." + mode, ProtocolErrors.NOT_CONNECTED, "device is offline");
        }
        Map<String, Object> params = viewParams(request);

        Result result;
        try {
            result = switch (mode) {
                case "section" -> {
                    if (request.section() == null) {
                        yield failure(requestId, V2Names.DISPLAY_SECTION_SET, ProtocolErrors.INVALID_VALUE,
                                "section is required when mode=section");
                    }
                    String sectionError = sectionCapabilityError(deviceId, request.section());
                    if (sectionError != null) {
                        yield new Result(requestId, V2Names.DISPLAY_SECTION_SET, false,
                                ProtocolErrors.UNSUPPORTED, true, false, Map.of("reason", sectionError));
                    }
                    // scene_id 透传：视图与规则组原子激活（指南 §5.2）
                    yield from(requestId, V2Names.DISPLAY_SECTION_SET,
                            primaryView.deliver(deviceId, request.section(),
                                    request.sceneId()));
                }
                case "image" -> publishImage(deviceId, requestId, request);
                case "canvas" -> publishCanvas(deviceId, requestId, request);
                default -> failure(requestId, "view", ProtocolErrors.INVALID_VALUE,
                        "mode must be one of: section / image / canvas");
            };
        } catch (IllegalArgumentException e) {
            result = failure(requestId, "view." + mode, ProtocolErrors.INVALID_VALUE, e.getMessage());
        } catch (RuntimeException e) {
            log.warn("主视图下发失败: device={}, mode={}", deviceId, mode, e);
            result = failure(requestId, "view." + mode, "internal_error", String.valueOf(e.getMessage()));
        }
        recordDebug(deviceId, journalEntry(requestId, "view." + mode, params, result));
        return result;
    }

    private String sectionCapabilityError(String deviceId, Object rawSection) {
        if (!(rawSection instanceof Map<?, ?> section)) {
            return "section 必须是对象";
        }
        Object rawType = section.containsKey("sectionType") ? section.get("sectionType") : section.get("type");
        if (!(rawType instanceof String sectionType) || sectionType.isBlank()) {
            return "section 必须声明 sectionType";
        }
        CapabilitySchemaV2 schema = capabilities.schemaOf(deviceId).orElse(null);
        if (schema == null || schema.surface() == null || schema.surface().ui() == null
                || schema.surface().ui().sectionTypes() == null) {
            return "目标设备 UI 能力 Schema 尚未同步";
        }
        if (!schema.surface().ui().sectionTypes().contains(sectionType)) {
            return "设备未声明支持 Section 类型: " + sectionType;
        }
        return null;
    }

    private Result publishImage(String deviceId, String requestId, DebugViewRequest request) {
        return failure(requestId, "view.image", ProtocolErrors.INVALID_VALUE, "请通过 view/image 上传已适配的 PNG/JPEG");
    }

    public Result publishImageFile(String deviceId, byte[] file) {
        return onDevice(deviceId, () -> directView(deviceId, () -> {
            String id = UUID.randomUUID().toString();
            Result result;
            try {
                result = from(id, "view.image", display.showImage(deviceId, file, null, true).get(90,
                        java.util.concurrent.TimeUnit.SECONDS));
            } catch (Exception error) { result = failure(id, "view.image", "display_failed", String.valueOf(error.getMessage())); }
            uiAccepted(deviceId, result);
            recordDebug(deviceId, journalEntry(id, "view.image", Map.of("bytes", file.length), result));
            return result;
        }));
    }

    private Result publishCanvas(String deviceId, String requestId, DebugViewRequest request) {
        int width = required(request.width(), "width");
        int height = required(request.height(), "height");
        int[] palette = palette(request.palette());
        PlatformRequestService.Outcome open = await(display.openCanvas(
                deviceId, width, height, palette.length, request.maxFps(), palette, request.sceneId()));
        return from(requestId, V2Names.DISPLAY_CANVAS_OPEN, open);
    }

    public Result republishView(String deviceId) {
        return onDevice(deviceId, () -> {
            String requestId = UUID.randomUUID().toString();
            Result result = directView(deviceId, () -> from(requestId, "display.republish", await(primaryView.republish(deviceId))));
            uiAccepted(deviceId, result);
            recordDebug(deviceId, journalEntry(requestId, "display.republish", Map.of(), result));
            return result;
        });
    }

    public Result sendViewFrame(String deviceId, byte[] frame) {
        return onDevice(deviceId, () -> {
            Result result = directView(deviceId, () -> sendViewFrameInternal(deviceId, frame));
            uiAccepted(deviceId, result);
            return result;
        });
    }

    private Result sendViewFrameInternal(String deviceId, byte[] frame) {
        String requestId = UUID.randomUUID().toString();
        String name = "display.frame";
        Result result;
        if (!capabilities.online(deviceId)) {
            result = failure(requestId, name, ProtocolErrors.NOT_CONNECTED, "device is offline");
        } else if (frame == null || frame.length == 0) {
            result = failure(requestId, name, ProtocolErrors.INVALID_VALUE, "frame body is empty");
        } else {
            DisplaySessionService.ViewMode mode = displaySessions.modeOf(deviceId);
            try {
                boolean sent = switch (mode) {
                    case CANVAS -> display.sendCanvasFrame(deviceId, frame);
                    default -> false;
                };
                result = sent
                        ? new Result(requestId, name, true, null, true, true, Map.of("bytes", frame.length))
                        : failure(requestId, name, ProtocolErrors.INVALID_VALUE,
                        "no active image/canvas session accepts this frame");
            } catch (ProtocolException e) {
                result = failure(requestId, name, e.code(), e.getMessage());
            }
        }
        recordDebug(deviceId, journalEntry(requestId, name,
                Map.of("bytes", frame == null ? 0 : frame.length), result));
        return result;
    }

    public Result completeView(String deviceId) {
        return onDevice(deviceId, () -> {
            Result result = directView(deviceId, () -> completeViewInternal(deviceId));
            uiAccepted(deviceId, result);
            return result;
        });
    }

    private Result completeViewInternal(String deviceId) {
        String requestId = UUID.randomUUID().toString();
        if (!capabilities.online(deviceId)) {
            return failure(requestId, "display.complete", ProtocolErrors.NOT_CONNECTED, "device is offline");
        }
        DisplaySessionService.ViewMode mode = displaySessions.modeOf(deviceId);
        if (mode != DisplaySessionService.ViewMode.CANVAS) {
            return failure(requestId, "display.complete", ProtocolErrors.INVALID_VALUE,
                    "no active image/canvas session");
        }
        String name = V2Names.DISPLAY_CANVAS_CLOSE;
        Result result = from(requestId, name, await(display.closeCanvas(deviceId)));
        recordDebug(deviceId, journalEntry(requestId, name, Map.of(), result));
        return result;
    }

    // ── 工具 ───────────────────────────────────────────────────────────────

    private PlatformRequestService.Outcome await(CompletableFuture<PlatformRequestService.Outcome> future) {
        try {
            return future.join();
        } catch (java.util.concurrent.CompletionException e) {
            log.warn("调试视图请求异步执行失败", e);
            return PlatformRequestService.Outcome.failure("internal_error");
        }
    }

    private Result from(String requestId, String name, PlatformRequestService.Outcome outcome) {
        return new Result(requestId, name, outcome.ok(), outcome.error(), true, true, Map.of());
    }

    private Result failure(String requestId, String name, String error, String reason) {
        Map<String, Object> extra = reason == null ? Map.of() : Map.of("reason", reason);
        return new Result(requestId, name, false, error, false, false, extra);
    }

    private DebugJournalEntry journalEntry(String requestId, String name,
                                          Map<String, Object> params, Result result) {
        return new DebugJournalEntry(requestId, name, params, result.ok(), result.error(),
                result.declared(), result.extra().isEmpty() ? null : result.extra(), Instant.now().toString());
    }

    private static int intParam(Map<String, Object> params, String key) {
        Object value = params.get(key);
        if (value instanceof Number n) {
            return n.intValue();
        }
        if (value instanceof String s && !s.isBlank()) {
            return Integer.parseInt(s.trim());
        }
        throw new IllegalArgumentException("参数 " + key + " 必须是整数");
    }

    private static String stringParam(Map<String, Object> params, String key) {
        Object value = params.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static int required(Integer value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private static int[] palette(java.util.List<Integer> palette) {
        if (palette == null) {
            throw new IllegalArgumentException("palette is required");
        }
        return palette.stream().mapToInt(value -> {
            if (value == null || value < 0 || value > 0xFFFF) {
                throw new IllegalArgumentException("palette entries must be RGB565 integers");
            }
            return value;
        }).toArray();
    }

    private static int bitsPerIndex(int paletteSize) {
        return paletteSize <= 2 ? 1 : paletteSize <= 4 ? 2 : 4;
    }

    private static Map<String, Object> viewParams(DebugViewRequest request) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("mode", request.mode());
        if (request.section() != null) values.put("section", request.section());
        if (request.sceneId() != null) values.put("scene_id", request.sceneId());
        if (request.width() != null) values.put("width", request.width());
        if (request.height() != null) values.put("height", request.height());
        if (request.palette() != null) values.put("palette", request.palette());
        if (request.maxFps() != null) values.put("maxFps", request.maxFps());
        return values;
    }
}
