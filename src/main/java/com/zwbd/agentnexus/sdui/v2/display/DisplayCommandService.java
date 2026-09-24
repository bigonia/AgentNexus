package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.v2.protocol.BinaryDataType;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 显示面下发：单 Section、全屏图片、Matrix Canvas。
 *
 * <p>终端接入指南 §6：LCD_085 只有一个 128×128 业务主视图，Template / Image / Canvas 三种模式
 * **互斥**，新主视图完整替换旧主视图，不存在页面栈与叠层。平台侧在发出新主视图前先结束本地记录的
 * 上一个会话，避免平台状态与终端状态脱节。</p>
 *
 * <p>类型名、字段与上限全部按指南 §6.1 的五类模板，平台在下发前自行校验，不依赖终端截断。</p>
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

    public DisplayCommandService(DisplaySessionService sessions,
                                 PlatformRequestService requests,
                                 DeviceSender sender,
                                 SectionViewResolver sectionViews) {
        this.sessions = sessions;
        this.requests = requests;
        this.sender = sender;
        this.sectionViews = sectionViews;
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
        DisplaySessionService.ViewMode previous = sessions.beginSection(deviceId);
        Object body = withSceneId(section, sceneId);
        log.info("下发 Section 主视图: device={}, sceneId={}, replaced={}", deviceId, sceneId, previous);
        return requests.send(deviceId, V2Names.DISPLAY_SECTION_SET, body);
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

    /** 开始接收全屏图片。调色板、索引位数与总长度随 begin 一并下发。 */
    public CompletableFuture<PlatformRequestService.Outcome> beginImage(String deviceId, int width, int height,
                                                                        int paletteSize, long expectedBytes,
                                                                        int[] paletteRgb565) {
        return beginImage(deviceId, width, height, paletteSize, expectedBytes, paletteRgb565, null);
    }

    /** 开始接收全屏图片并原子激活某个规则组。 */
    public CompletableFuture<PlatformRequestService.Outcome> beginImage(String deviceId, int width, int height,
                                                                        int paletteSize, long expectedBytes,
                                                                        int[] paletteRgb565, String sceneId) {
        DisplaySessionService.ViewMode previous =
                sessions.beginImage(deviceId, width, height, paletteSize, expectedBytes);
        // 屏幕不再是 Section：丢弃 Section 快照，否则"规则替换后重推当前视图"会把这份过时的
        // Section 覆盖到刚显示出来的图片上——看起来成功了，实际把界面换错。
        sectionViews.forget(deviceId);
        Map<String, Object> body = frameSessionBody(width, height, paletteSize, paletteRgb565, sceneId);
        log.info("开始图片主视图: device={}, {}x{}, palette={}, bits={}, expectedBytes={}, replaced={}",
                deviceId, width, height, paletteSize, body.get(BITS_PER_INDEX_FIELD), expectedBytes, previous);
        return requests.send(deviceId, V2Names.DISPLAY_IMAGE_BEGIN, body);
    }

    /**
     * 发送一段图片数据。
     *
     * <p>04§8：图片属于有界对象，依赖当前连接的有序传输；无活动生命周期时明确失败。</p>
     */
    public boolean sendImageChunk(String deviceId, byte[] chunk) {
        if (sessions.modeOf(deviceId) != DisplaySessionService.ViewMode.IMAGE) {
            log.debug("无活动图片生命周期，图片数据丢弃: device={}", deviceId);
            return false;
        }
        boolean sent = sender.sendBinary(deviceId, BinaryDataType.IMAGE, chunk);
        if (sent) {
            sessions.onImageChunk(deviceId, chunk);
        }
        return sent;
    }

    /** 结束图片传输。数据不足时按不完整对象处理，可由平台从头上重发（04§6）。 */
    public CompletableFuture<PlatformRequestService.Outcome> endImage(String deviceId) {
        boolean complete = sessions.completeImage(deviceId);
        if (!complete) {
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure(ProtocolErrors.INVALID_VALUE));
        }
        return requests.send(deviceId, V2Names.DISPLAY_IMAGE_END, Map.of());
    }

    /** 打开 Canvas 会话并原子激活某个规则组。03§4：会话开始时完整提供分辨率、调色板与索引位数。 */
    public CompletableFuture<PlatformRequestService.Outcome> openCanvas(String deviceId, int width, int height,
                                                                        int paletteSize, Integer maxFps,
                                                                        int[] paletteRgb565) {
        return openCanvas(deviceId, width, height, paletteSize, maxFps, paletteRgb565, null);
    }

    /**
     * 打开 Canvas 会话。
     *
     * <p>{@code maxFps} 不再下发：终端接入指南 §6.2 的 begin/open body 只有
     * {@code scene_id} / {@code width} / {@code height} / {@code bits_per_index} / {@code palette}，
     * 没有帧率字段。它现在纯粹是平台侧的发送节奏上限，由会话对象自己守。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> openCanvas(String deviceId, int width, int height,
                                                                        int paletteSize, Integer maxFps,
                                                                        int[] paletteRgb565, String sceneId) {
        DisplaySessionService.ViewMode previous = sessions.openCanvas(deviceId, width, height, paletteSize, maxFps);
        // 同 beginImage：屏幕不再是 Section，Section 快照必须作废
        sectionViews.forget(deviceId);
        Map<String, Object> body = frameSessionBody(width, height, paletteSize, paletteRgb565, sceneId);
        log.info("打开 Canvas 会话: device={}, {}x{}, palette={}, bits={}, maxFps={}(平台侧), replaced={}",
                deviceId, width, height, paletteSize, body.get(BITS_PER_INDEX_FIELD), maxFps, previous);
        return requests.send(deviceId, V2Names.DISPLAY_CANVAS_OPEN, body);
    }

    // ── 索引帧会话的公共 body ────────────────────────────────────────────────

    /** Image / Canvas 的 begin / open body 字段名，取值来自终端接入指南 §6.2。 */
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
        long frameBytes = (long) width * height * bitsPerIndex(paletteSize) / 8;
        if (frameBytes > 8192) {
            throw new IllegalArgumentException("单帧字节数 " + frameBytes + " 超过终端上限 8192");
        }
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
        sender.sendCanvasFrame(deviceId, frame);
        return true;
    }

    /** 关闭 Canvas 会话。 */
    public CompletableFuture<PlatformRequestService.Outcome> closeCanvas(String deviceId) {
        sessions.closeCanvas(deviceId);
        return requests.send(deviceId, V2Names.DISPLAY_CANVAS_CLOSE, Map.of());
    }

    /**
     * 业务清理时清空主视图。
     *
     * <p>03§1、01§6.1：{@code business.reset} 会清除当前业务 UI 和本地导航状态；
     * 系统界面只在业务未建立、被 reset 清空或连接被确认断开时才能接管。</p>
     */
    public void clear(String deviceId) {
        sessions.clear(deviceId);
    }
}
