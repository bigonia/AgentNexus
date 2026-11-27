package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 平台侧主视图会话跟踪。
 *
 * <p>03_UI_MODEL.md §1：LCD_085 同一时间只存在一个平台主视图，三种主视图互斥，新的主视图完整替换
 * 旧主视图。§5 又强调图片与 Canvas 的产品语义和生命周期保持独立，不能因为底层复用而合并成
 * 含义模糊的通用 UI 消息。因此这里按模式分别跟踪，而不是抽象成一个统一的"显示对象"。</p>
 *
 * <p>平台侧需要这份状态只为了实现两件事：</p>
 * <ol>
 *   <li>在发出新主视图前结束上一个生命周期（03§1、04§8.1）；</li>
 *   <li>校验图片与 Canvas 的数据长度、调色板与分辨率上限（03§4.3）。</li>
 * </ol>
 *
 * <p>它仅保留有界的最后完整帧，用于规则替换后重新激活画面；不镜像设备所有显示细节，也不对
 * 平台进程重启提供 Image/Canvas 恢复。</p>
 */
@Slf4j
@Service
public class DisplaySessionService {

    /** 主视图模式。{@code NONE} 表示当前无平台主视图（业务未接入或已被 reset 清空）。 */
    public enum ViewMode {
        NONE, SECTION, IMAGE, CANVAS
    }

    /** 全屏图片参数。 */
    public record ImageSpec(int width, int height, String format, long expectedBytes) {}

    /** 可在规则替换后重投的完整 Image。 */
    public record ImageSnapshot(ImageSpec spec, byte[] frame) {}

    public record ResourceImageSnapshot(String sha256, long size) {}

    /** Canvas 会话参数；maxFps 是平台发送节奏上限，不属于终端 open wire 字段。 */
    public record CanvasSpec(int width, int height, int paletteSize, Integer maxFps) {}

    /** 可重开的 Canvas 参数与最新帧。 */
    public record CanvasSnapshot(CanvasSpec spec, int[] paletteRgb565, byte[] frame) {}

    /** 单设备主视图状态。 */
    public static final class DeviceDisplayState {

        private ViewMode mode = ViewMode.NONE;
        private String sceneId;
        private ImageSpec imageSpec;
        private CanvasSpec canvasSpec;
        private long imageBytesReceived;
        private ImageSnapshot imageSnapshot;
        private ResourceImageSnapshot resourceImage;
        private long canvasFramesReceived;
        private long canvasFramesRejected;
        private byte[] latestCanvasFrame;
        private int[] canvasPalette;

        public ViewMode mode() {
            return mode;
        }

        public ImageSpec imageSpec() {
            return imageSpec;
        }

        public CanvasSpec canvasSpec() {
            return canvasSpec;
        }

        public long imageBytesReceived() {
            return imageBytesReceived;
        }

        public long canvasFramesReceived() {
            return canvasFramesReceived;
        }

        public long canvasFramesRejected() {
            return canvasFramesRejected;
        }
    }

    private final Map<String, DeviceDisplayState> states = new ConcurrentHashMap<>();

    public ViewMode modeOf(String deviceId) {
        return state(deviceId).mode;
    }

    public DeviceDisplayState snapshot(String deviceId) {
        return state(deviceId);
    }

    public Optional<String> currentSceneId(String deviceId) {
        return Optional.ofNullable(state(deviceId).sceneId);
    }

    public void rememberScene(String deviceId, String sceneId) {
        state(deviceId).sceneId = sceneId == null || sceneId.isBlank() ? null : sceneId;
    }

    public Optional<CanvasSpec> canvasSpec(String deviceId) {
        return Optional.ofNullable(state(deviceId).canvasSpec);
    }

    public Optional<ImageSpec> imageSpec(String deviceId) {
        return Optional.ofNullable(state(deviceId).imageSpec);
    }

    public Optional<ImageSnapshot> imageSnapshot(String deviceId) {
        return Optional.ofNullable(state(deviceId).imageSnapshot)
                .map(snapshot -> new ImageSnapshot(snapshot.spec(), snapshot.frame().clone()));
    }

    public Optional<ResourceImageSnapshot> resourceImageSnapshot(String deviceId) {
        return Optional.ofNullable(state(deviceId).resourceImage);
    }

    public void rememberResourceImage(String deviceId, ResourceImageSnapshot image) {
        clear(deviceId);
        state(deviceId).resourceImage = image;
    }

    public Optional<CanvasSnapshot> canvasSnapshot(String deviceId) {
        DeviceDisplayState state = state(deviceId);
        if (state.canvasSpec == null || state.latestCanvasFrame == null || state.canvasPalette == null) {
            return Optional.empty();
        }
        return Optional.of(new CanvasSnapshot(state.canvasSpec, state.canvasPalette.clone(), state.latestCanvasFrame.clone()));
    }

    public void setCanvasPalette(String deviceId, int[] paletteRgb565) {
        state(deviceId).canvasPalette = paletteRgb565 == null ? null : paletteRgb565.clone();
    }

    public void rememberImage(String deviceId, ImageSnapshot image) {
        beginSection(deviceId);
        DeviceDisplayState state = state(deviceId);
        state.mode = ViewMode.IMAGE;
        state.imageSpec = image.spec();
        state.imageBytesReceived = image.frame().length;
        state.imageSnapshot = new ImageSnapshot(image.spec(), image.frame().clone());
    }

    /**
     * 开始一个新的 Section 主视图，结束上一个互斥主视图。
     *
     * @return 被替换掉的旧模式，便于日志与观测
     */
    public ViewMode beginSection(String deviceId) {
        DeviceDisplayState state = state(deviceId);
        ViewMode previous = replace(state, ViewMode.SECTION);
        state.imageSpec = null;
        state.imageSnapshot = null;
        state.canvasSpec = null;
        state.latestCanvasFrame = null;
        state.canvasPalette = null;
        state.imageBytesReceived = 0L;
        return previous;
    }

    /** 打开 Canvas 会话。 */
    public ViewMode openCanvas(String deviceId, int width, int height, int paletteSize, Integer maxFps) {
        DeviceDisplayState state = state(deviceId);
        ViewMode previous = replace(state, ViewMode.CANVAS);
        state.canvasSpec = new CanvasSpec(width, height, paletteSize, maxFps);
        state.canvasPalette = null;
        state.latestCanvasFrame = null;
        state.imageSpec = null;
        state.imageSnapshot = null;
        state.canvasFramesReceived = 0L;
        state.canvasFramesRejected = 0L;
        return previous;
    }

    /**
     * 校验并记录一帧 Canvas 数据。
     *
     * @return 校验是否通过；不通过时帧被拒绝并计数，会话保持
     */
    public boolean onCanvasFrame(String deviceId, byte[] frame) {
        DeviceDisplayState state = state(deviceId);
        if (state.mode != ViewMode.CANVAS || state.canvasSpec == null) {
            return false;
        }
        CanvasSpec spec = state.canvasSpec;
        int pixelCount = spec.width() * spec.height();
        try {
            PaletteImageCodec.validateIndexMatrix(frame, pixelCount, spec.paletteSize());
        } catch (RuntimeException e) {
            state.canvasFramesRejected++;
            log.warn("Canvas 帧校验失败并被拒绝: device={}, error={}", deviceId, e.getMessage());
            return false;
        }
        state.canvasFramesReceived++;
        return true;
    }

    public void rememberCanvasFrame(String deviceId, byte[] frame) {
        DeviceDisplayState state = state(deviceId);
        if (state.mode == ViewMode.CANVAS && state.canvasSpec != null && frame != null) {
            state.latestCanvasFrame = frame.clone();
        }
    }

    /** 关闭 Canvas 会话。 */
    public ViewMode closeCanvas(String deviceId) {
        DeviceDisplayState state = state(deviceId);
        ViewMode previous = state.mode;
        state.mode = ViewMode.NONE;
        state.sceneId = null;
        state.canvasSpec = null;
        state.canvasPalette = null;
        state.latestCanvasFrame = null;
        state.canvasFramesReceived = 0L;
        state.canvasFramesRejected = 0L;
        return previous;
    }

    /**
     * 清空当前主视图。
     *
     * <p>{@code business.reset} 会调用此方法（01§6.1「清除当前业务 UI 和本地导航状态」）。</p>
     */
    public void clear(String deviceId) {
        states.remove(deviceId);
    }

    private DeviceDisplayState state(String deviceId) {
        return states.computeIfAbsent(deviceId, key -> new DeviceDisplayState());
    }

    private ViewMode replace(DeviceDisplayState state, ViewMode next) {
        state.resourceImage = null;
        ViewMode previous = state.mode;
        if (previous != ViewMode.NONE && previous != next) {
            log.debug("主视图被替换: {} -> {}", previous, next);
        }
        state.mode = next;
        state.sceneId = null;
        return previous;
    }

    /** 供上层判断是否需要先关闭旧会话。 */
    public boolean hasActiveView(String deviceId) {
        return modeOf(deviceId) != ViewMode.NONE;
    }

    /** 当前模式对应的名称，用于错误信息与日志。 */
    public String modeName(String deviceId) {
        return modeOf(deviceId).name().toLowerCase();
    }

    /** 无活动主视图时的标准错误。 */
    public static String noActiveStreamError() {
        return ProtocolErrors.NO_ACTIVE_STREAM;
    }
}
