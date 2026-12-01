package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * 显示面下发：单 Section、全屏图片、Matrix Canvas。
 *
 * <p>终端接入指南 §6：终端只有一个业务主视图，Template / Image / Canvas 三种模式
 * **互斥**，新主视图完整替换旧主视图，不存在页面栈与叠层。平台侧在发出新主视图前先结束本地记录的
 * 上一个会话，避免平台状态与终端状态脱节。</p>
 *
 * <p>类型名、字段与上限按原生模板收敛后的三类（文本、指标卡、菜单），平台在下发前自行校验，不依赖终端截断。</p>
 *
 * <p>{@code display.section.set} / {@code display.image.begin} / {@code display.canvas.open}
 * 都可携带可选 {@code scene_id}：**携带时视图与规则组原子激活**，不携带时新视图生效但不激活任何
 * 规则组（§5.2）。因此规则组不是独立激活的，必须随一次视图下发。</p>
 */
@Slf4j
@Service
public class DisplayCommandService {

    /** 视图与规则组原子激活时使用的可选字段。 */
    public static final String SCENE_ID_FIELD = "scene_id";

    private final DisplaySessionService sessions;
    private final PlatformRequestService requests;
    private final DeviceSender sender;
    private final SectionViewResolver sectionViews;
    private final CapabilityQueryService capabilities;
    private final MenuSectionTokenResolver menuTokens;
    private LocalPageService localPages;
    @org.springframework.beans.factory.annotation.Autowired
    public void setLocalPages(LocalPageService pages) { this.localPages = pages; }
    private CustomPageValidator customPages;
    private PageNavigationService navigation;

    @org.springframework.beans.factory.annotation.Autowired
    public void setNavigation(PageNavigationService navigation) { this.navigation = navigation; }

    public CompletableFuture<PlatformRequestService.Outcome> returnPage(String deviceId, String expectedScene, String expectedPage) {
        if (navigation == null || sessions.modeOf(deviceId) != DisplaySessionService.ViewMode.SECTION)
            return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("no_parent_page"));
        String scene = sessions.currentSceneId(deviceId).orElse(null);
        if (!java.util.Objects.equals(expectedScene, scene == null ? "" : scene))
            return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("page_changed"));
        Map<String, Object> parent = navigation.parent(deviceId, expectedPage, scene);
        if (parent == null) return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("no_parent_page"));
        return sendSection(deviceId, parent, scene);
    }

    public void forgetNavigation(String deviceId) { if (navigation != null) navigation.forget(deviceId); }

    @org.springframework.beans.factory.annotation.Autowired
    public void setCustomPages(CustomPageValidator customPages) { this.customPages = customPages; }

    private com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry;


    @org.springframework.beans.factory.annotation.Autowired
    public void setSceneRegistry(com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry sceneRegistry) {
        this.sceneRegistry = sceneRegistry;
    }

    private boolean allowsView(String deviceId, String sceneId) {
        return sceneRegistry == null || sceneRegistry.allowsView(deviceId, sceneId);
    }

    public DisplayCommandService(DisplaySessionService sessions,
                                 PlatformRequestService requests,
                                 DeviceSender sender,
                                 SectionViewResolver sectionViews,
                                 CapabilityQueryService capabilities,
                                 MenuSectionTokenResolver menuTokens) {
        this.sessions = sessions;
        this.requests = requests;
        this.sender = sender;
        this.sectionViews = sectionViews;
        this.capabilities = capabilities;
        this.menuTokens = menuTokens;
    }

    /** 下发单个全屏 Section，完整替换当前主视图；不激活规则组。 */
    public CompletableFuture<PlatformRequestService.Outcome> sendSection(String deviceId, Object section) {
        return sendSection(deviceId, section, null);
    }

    /**
     * 下发单个全屏 Section 并原子激活某个规则组。
     *
     * @param sceneId 规则组 id；为空表示不激活任何规则组
     */
    public CompletableFuture<PlatformRequestService.Outcome> sendSection(String deviceId, Object section,
                                                                         String sceneId) {
        if (!allowsView(deviceId, sceneId)) return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("scene_busy"));
        Object wireBody = toWireSection(withSceneId(menuTokens.resolve(deviceId, section, sceneId), sceneId));
        if (localPages != null && wireBody instanceof Map<?, ?> raw) {
            Map<String, Object> content = new LinkedHashMap<>();
            raw.forEach((key, value) -> content.put(key.toString(), value));
            Set.of("scene_id", "page_id", "back_page_id", "expected").forEach(content::remove);
            var installed = localPages.matching(deviceId, sceneId, section instanceof Map<?, ?> original
                    ? java.util.Objects.toString(original.get("sectionId"), java.util.Objects.toString(original.get("pageId"), null)) : null, content);
            if (installed.isPresent()) return localPages.display(deviceId, installed.get(), content);
        }
        Object body = navigation == null ? wireBody : navigation.prepare(deviceId, wireBody, sceneId);
        CompletableFuture<Void> validated = CompletableFuture.completedFuture(null);
        if (body instanceof Map<?, ?> wire && wire.get("type") instanceof String type) {
            Map<Object, Object> fields = new java.util.LinkedHashMap<>(wire);
            fields.remove("type");
            fields.remove("scene_id");
            if (customPages != null && customPages.custom(type)) validated = customPages.validateForSend(deviceId, type, fields);
        }
        return validated.thenCompose(ignored -> transitionCanvasView(deviceId, V2Names.DISPLAY_SECTION_SET, body, () -> {
                DisplaySessionService.ViewMode previous = sessions.beginSection(deviceId);
                sessions.rememberScene(deviceId, sceneId);
                if (navigation != null) navigation.accepted(deviceId, body, sceneId);
                if (body instanceof Map<?, ?> raw) {
                    Map<String, Object> snapshot = new LinkedHashMap<>();
                    raw.forEach((key, value) -> snapshot.put(String.valueOf(key), value));
                    sectionViews.remember(deviceId, snapshot, sceneId);
                }
                if (sceneRegistry != null) sceneRegistry.viewAccepted(deviceId, sceneId);
                log.debug("下发 Section 主视图: device={}, sceneId={}, replaced={}", deviceId, sceneId, previous);
        })).whenComplete((outcome, error) -> {
            if (customPages != null && body instanceof Map<?, ?> wire
                    && wire.get("type") instanceof String type && customPages.custom(type)
                    && (error != null || outcome == null || !outcome.ok())) customPages.refreshAfterFailure(deviceId);
        });
    }

    /**
     * Pause the previous Canvas producer before a new mutually-exclusive view request is written.
     * A failed transition restores the last pending frame; a successful ACK clears the old drain.
     */
    private CompletableFuture<PlatformRequestService.Outcome> transitionCanvasView(
            String deviceId, String requestName, Object body, Runnable onAccepted) {
        sender.pauseCanvasForClose(deviceId);
        try {
            return requests.send(deviceId, requestName, body).whenComplete((outcome, error) -> {
                if (error == null && outcome != null && outcome.ok()) {
                    synchronized (sessions.snapshot(deviceId)) {
                        try {
                            networkImages.invalidate(deviceId);
                            onAccepted.run();
                        } finally {
                            sender.clearCanvasState(deviceId);
                        }
                    }
                } else {
                    sender.resumeCanvasAfterFailedClose(deviceId);
                }
            });
        } catch (RuntimeException error) {
            sender.resumeCanvasAfterFailedClose(deviceId);
            throw error;
        }
    }

    /** 把 {@code scene_id} 合并进 body；section 不是 Map 时原样下发（调试用）。 */
    private static Object withSceneId(Object section, String sceneId) {
        if (sceneId == null || sceneId.isBlank() || !(section instanceof Map<?, ?> source)) {
            return section;
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        source.forEach((key, value) -> merged.put(String.valueOf(key), value));
        merged.put(SCENE_ID_FIELD, sceneId);
        return merged;
    }

    /**
     * Platform snapshots use {@code sectionId/sectionType/fields}; the terminal wire format uses
     * {@code type} with template fields at the top level. Keep the conversion at the transport edge
     * so snapshots remain suitable for persistence and replay.
     */
    private static Object toWireSection(Object section) {
        if (!(section instanceof Map<?, ?> source)
                || !(source.get("sectionType") instanceof String sectionType)
                || !(source.get("fields") instanceof Map<?, ?> fields)) {
            return section;
        }

        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("type", sectionType);
        Object sceneId = source.get(SCENE_ID_FIELD);
        if (sceneId != null) {
            wire.put(SCENE_ID_FIELD, sceneId);
        }
        if (source.containsKey("pageId")) wire.put("page_id", source.get("pageId"));
        if (source.containsKey("backPageId")) wire.put("back_page_id", source.get("backPageId"));
        fields.forEach((key, value) -> {
            String name = String.valueOf(key);
            if (Set.of("type", SCENE_ID_FIELD, "page_id", "back_page_id").contains(name))
                throw new IllegalArgumentException("业务字段不能使用保留名称：" + name);
            wire.put(name, value);
        });
        return wire;
    }

    private NetworkImageService networkImages;

    @org.springframework.beans.factory.annotation.Autowired
    public void setNetworkImages(NetworkImageService service) { this.networkImages = service; }

    public CompletableFuture<PlatformRequestService.Outcome> showImage(String deviceId, Object source,
                                                                       String sceneId, boolean prepared) {
        return networkImages.show(deviceId, source, sceneId, prepared);
    }

    public CompletableFuture<PlatformRequestService.Outcome> endImage(String deviceId) {
        networkImages.invalidate(deviceId);
        return requests.send(deviceId, V2Names.DISPLAY_IMAGE_END, null);
    }

    /** 打开 Canvas 会话并原子激活某个规则组。03§4：会话开始时完整提供分辨率、调色板与索引位数。 */
    public CompletableFuture<PlatformRequestService.Outcome> openCanvas(String deviceId, int width, int height,
                                                                        int paletteSize, int[] paletteRgb565) {
        return openCanvas(deviceId, width, height, paletteSize, paletteRgb565, null);
    }

    /**
     * 打开 Canvas 会话。Canvas 只保留一张静态画面：open 的 wire body 只有
     * {@code scene_id} / {@code width} / {@code height} / {@code bits_per_index} / {@code palette}，
     * 没有帧率字段，也没有帧序列。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> openCanvas(String deviceId, int width, int height,
                                                                        int paletteSize,
                                                                        int[] paletteRgb565, String sceneId) {
        if (!allowsView(deviceId, sceneId)) return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("scene_busy"));
        validateAgainstDeviceSchema(deviceId, "canvas", width, height, paletteSize);
        Map<String, Object> body = frameSessionBody(width, height, paletteSize, paletteRgb565, sceneId);
        return transitionCanvasView(deviceId, V2Names.DISPLAY_CANVAS_OPEN, body, () -> {
                DisplaySessionService.ViewMode previous = sessions.openCanvas(deviceId, width, height, paletteSize);
                sessions.rememberScene(deviceId, sceneId);
                if (sceneRegistry != null) sceneRegistry.viewAccepted(deviceId, sceneId);
                sessions.setCanvasPalette(deviceId, paletteRgb565);
                // 与 Image 相同：请求确认前继续保留旧 Section 快照。
                sectionViews.forget(deviceId);
                log.info("打开 Canvas 会话: device={}, {}x{}, palette={}, bits={}, replaced={}",
                        deviceId, width, height, paletteSize, body.get(BITS_PER_INDEX_FIELD), previous);
        });
    }

    // ── 索引帧会话的公共 body ────────────────────────────────────────────────

    /** Canvas open 的索引帧字段名，普通图片不使用调色板。 */
    private static final String BITS_PER_INDEX_FIELD = "bits_per_index";
    private static final String PALETTE_FIELD = "palette";

    /** 终端只接受这三种调色板尺寸（指南 §6.2）。 */
    private static final List<Integer> ALLOWED_PALETTE_SIZES = List.of(2, 4, 16);

    /** 终端只接受这四种边长，且要求宽高相同（指南 §6.2）。 */
    private static final List<Integer> ALLOWED_FRAME_SIZES = List.of(16, 32, 64, 128);

    /**
     * 构造一次索引帧会话的开始 body，并在下发前完成与终端同等的校验。
     *
     * <p>字段名与取值域都必须与终端一致：早期实现用的是 {@code paletteSize} / {@code paletteRgb565} /
     * {@code totalBytes}，终端一个都不认识，请求会在 {@code invalid_request} 上失败而平台侧看不出原因。
     * 平台先校验是为了不让必然被拒的请求占掉一次往返 —— §6.2 明确要求"平台应在下发前校验，
     * 不应依赖终端截断"。</p>
     */
    private static Map<String, Object> frameSessionBody(int width, int height, int paletteSize,
                                                        int[] paletteRgb565, String sceneId) {
        validateFrameGeometry(width, height, paletteSize, paletteRgb565);
        Map<String, Object> body = new LinkedHashMap<>();
        if (sceneId != null && !sceneId.isBlank()) {
            body.put(SCENE_ID_FIELD, sceneId);
        }
        body.put("width", width);
        body.put("height", height);
        body.put(BITS_PER_INDEX_FIELD, bitsPerIndex(paletteSize));
        body.put(PALETTE_FIELD, paletteRgb565 == null ? new int[0] : paletteRgb565);
        return body;
    }

    private static void validateFrameGeometry(int width, int height, int paletteSize, int[] palette) {
        if (width != height || !ALLOWED_FRAME_SIZES.contains(width)) {
            throw new IllegalArgumentException(
                    "width/height 必须相同且为 " + ALLOWED_FRAME_SIZES + " 之一，实际 " + width + "x" + height);
        }
        if (!ALLOWED_PALETTE_SIZES.contains(paletteSize)) {
            throw new IllegalArgumentException(
                    "调色板元素数必须为 " + ALLOWED_PALETTE_SIZES + " 之一，实际 " + paletteSize);
        }
        if (palette == null || palette.length != paletteSize) {
            throw new IllegalArgumentException(
                    "调色板元素数与声明不符: 声明 " + paletteSize
                            + "，实际 " + (palette == null ? 0 : palette.length));
        }
        for (int index = 0; index < palette.length; index++) {
            if (palette[index] < 0 || palette[index] > 0xFFFF) {
                throw new IllegalArgumentException("RGB565 调色板项必须在 0..65535 范围内: index="
                        + index + ", value=" + palette[index]);
            }
        }
        long frameBytes = expectedFrameBytes(width, height, paletteSize);
        if (frameBytes > 8192) {
            throw new IllegalArgumentException("单帧字节数 " + frameBytes + " 超过协议上限 8192");
        }
    }

    private void validateAgainstDeviceSchema(String deviceId, String mode, int width, int height, int paletteSize) {
        CapabilitySchemaV2 schema = capabilities.schemaOf(deviceId).orElseThrow(() ->
                new IllegalArgumentException("目标设备能力 Schema 尚未同步，不能校验 " + mode + " 上限"));
        CapabilitySchemaV2.Surface surface = schema.surface();
        if (surface == null || surface.ui() == null || surface.ui().viewModes() == null
                || !surface.ui().viewModes().contains(mode)) {
            throw new IllegalArgumentException("目标设备未声明支持主视图模式: " + mode);
        }
        CapabilitySchemaV2.CanvasSpec indexedSurface = surface.canvas();
        String resolution = width + "x" + height;
        if (indexedSurface == null || indexedSurface.resolutions() == null
                || !indexedSurface.resolutions().contains(resolution)) {
            throw new IllegalArgumentException("目标设备未声明支持索引帧分辨率: " + resolution);
        }

        if (expectedFrameBytes(width, height, paletteSize) > 8192
                || indexedSurface.colorBits() == null || !indexedSurface.colorBits().contains(bitsPerIndex(paletteSize))) {
            throw new IllegalArgumentException("目标设备未声明该 Canvas 索引位深或帧超限");
        }
    }

    private static long expectedFrameBytes(int width, int height, int paletteSize) {
        return ((long) width * height * bitsPerIndex(paletteSize) + 7L) / 8L;
    }

    /** 调色板元素数决定索引位数：2→1bpp、4→2bpp、16→4bpp（指南 §6.2）。 */
    private static int bitsPerIndex(int paletteSize) {
        if (paletteSize <= 2) {
            return 1;
        }
        return paletteSize <= 4 ? 2 : 4;
    }

    /**
     * 发送一帧 Canvas 数据。
     *
     * <p>非阻塞、只保留最新帧（03§4.3）。帧先做本地校验，避免把必然被终端拒绝的数据推上网络。</p>
     */
    public boolean sendCanvasFrame(String deviceId, byte[] frame) {
        if (sessions.modeOf(deviceId) != DisplaySessionService.ViewMode.CANVAS) {
            log.debug("无活动 Canvas 会话，帧丢弃: device={}", deviceId);
            return false;
        }
        if (!sessions.onCanvasFrame(deviceId, frame)) {
            return false;
        }
        boolean queued = sender.sendCanvasFrame(deviceId, BinaryDataType.CANVAS, frame);
        if (queued) sessions.rememberCanvasFrame(deviceId, frame);
        return queued;
    }

    /** 关闭 Canvas 会话。 */
    public CompletableFuture<PlatformRequestService.Outcome> closeCanvas(String deviceId) {
        sender.pauseCanvasForClose(deviceId);
        try {
            return requests.send(deviceId, V2Names.DISPLAY_CANVAS_CLOSE, Map.of()).whenComplete((outcome, error) -> {
                if (error == null && outcome != null && outcome.ok()) {
                    synchronized (sessions.snapshot(deviceId)) {
                        sessions.closeCanvas(deviceId);
                        sender.clearCanvasState(deviceId);
                    }
                } else {
                    sender.resumeCanvasAfterFailedClose(deviceId);
                }
            });
        } catch (RuntimeException error) {
            sender.resumeCanvasAfterFailedClose(deviceId);
            throw error;
        }
    }

    /**
     * 业务清理时清空主视图。
     *
     * <p>03§1、01§6.1：{@code business.reset} 会清除当前业务 UI 和本地导航状态；
     * 系统界面只在业务未建立、被 reset 清空或连接被确认断开时才能接管。</p>
     */
    public void clear(String deviceId) {
        networkImages.invalidate(deviceId);
        sessions.clear(deviceId);
        sender.clearCanvasState(deviceId);
    }

    /** 暂停 Canvas 入队，供 business.reset 在请求发出前调用。 */
    public void pauseCanvasForBusinessReset(String deviceId) {
        sender.pauseCanvasForClose(deviceId);
    }

    /** business.reset 失败时恢复此前的 Canvas 待发帧。 */
    public void resumeCanvasAfterFailedBusinessReset(String deviceId) {
        sender.resumeCanvasAfterFailedClose(deviceId);
    }
}
