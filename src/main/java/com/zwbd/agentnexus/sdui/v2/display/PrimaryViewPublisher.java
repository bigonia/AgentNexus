package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.resource.device.ResourceImageDisplayService;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 主视图发布入口：通过 {@code display.section.set} 下发一个完整 v2 Section。
 *
 * <p>业务 UI 只有这一条出口。旧实现里每个下发点自己调用
 * 各调用点自行管理快照，导致"平台最后下发了什么"出现多份答案；现在快照由
 * {@link SectionViewResolver} 管理，下发归 {@link DisplayCommandService}，本类只把两者接起来。</p>
 *
 * <h2>{@code scene_id} 为什么必须从这里走</h2>
 * <p>终端的规则组不能单独激活，只能随一次视图下发原子生效。视图和规则组归属因此由同一组件维护：</p>
 * <ol>
 *   <li>凡视图切换都显式携带目标业务的 {@code scene_id}；</li>
 *   <li>临时业务结束后可重推主业务视图，见 {@link #reactivateScene}。</li>
 * </ol>
 * <p>两者都依赖"这块界面上正在生效哪个规则组"这一份状态，因此把它与 Section 快照存在同一处
 * （{@link SectionViewResolver}），而不是让每个调用方各自记。</p>
 *
 * <h2>同步与异步两个入口</h2>
 * <p>{@code publish*} 系列是同步的：调用方（主视图设置、UI 更新）本就是同步语义，
 * 返回"是否发布成功"比返回 future 更贴合它们的用法。{@link #reactivateScene} 是异步的——它可能由
 * 设备消息处理流程调用，那个线程正是设备的 WebSocket 消息线程，
 * 在那里等待本设备的下一次回包会把消息处理卡住（重了就成死等）。</p>
 */
@Slf4j
@Service
public class PrimaryViewPublisher {

    private final DisplayCommandService display;
    private final DisplaySessionService sessions;
    private final SectionViewResolver resolver;
    private final V2ProtocolProperties properties;
    private final ResourceImageDisplayService resourceImages;

    public PrimaryViewPublisher(DisplayCommandService display,
                                DisplaySessionService sessions,
                                SectionViewResolver resolver,
                                V2ProtocolProperties properties,
                                ResourceImageDisplayService resourceImages) {
        this.display = display;
        this.sessions = sessions;
        this.resolver = resolver;
        this.properties = properties;
        this.resourceImages = resourceImages;
    }

    /** 直接发布一个已收敛的 Section；规则组归属不变。 */
    public boolean publishSection(String deviceId, Map<String, Object> section) {
        return publishSection(deviceId, section, currentSceneId(deviceId).orElse(null));
    }

    /**
     * 发布一个已收敛的 Section，并原子激活某个规则组。
     *
     * @param sceneId 规则组 id；为空表示只换界面、不激活规则组
     */
    public boolean publishSection(String deviceId, Map<String, Object> section, String sceneId) {
        return deliver(deviceId, section, sceneId).ok();
    }

    /**
     * 同步下发一个主视图并记住快照，返回请求终态。
     *
     * <p>调试域需要原始错误码（{@code not_connected} / {@code scene_not_found} 等）才能提示用户，
     * 压成 {@code boolean} 会丢掉这一层，因此核心方法返回 {@link PlatformRequestService.Outcome}，
     * {@code publish*} 系列在它之上做 boolean 包装。</p>
     */
    public PlatformRequestService.Outcome deliver(String deviceId, Object section, String sceneId) {
        PlatformRequestService.Outcome outcome = await(sendAndRemember(deviceId, section, sceneId));
        if (!outcome.ok()) {
            log.warn("主视图下发失败: device={}, sceneId={}, error={}", deviceId, sceneId, outcome.error());
        }
        return outcome;
    }

    /**
     * 用当前的界面重新激活一个规则组，不阻塞调用方。
     *
     * <p>用于临时业务结束后恢复主业务交互，或业务切换时将目标规则组与视图一起激活。</p>
     *
     * <p>没有主视图快照时<b>不猜也不造</b>：没有界面就没有规则组能挂靠的对象，如实失败并记日志。
     * 这里刻意不下发一份自造的占位界面——界面内容属于界面资源域，伪造一份会掩盖"这台设备根本没配
     * 界面"这个真实问题。</p>
     *
     * <p>返回 future 而不是 {@code boolean}：调用方可能跑在设备的
     * WebSocket 消息线程上，在那里等本设备的下一次回包会把该连接的消息处理卡住。结果只用于记日志。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> reactivateScene(String deviceId, String sceneId) {
        var localImage = sessions.resourceImageSnapshot(deviceId);
        if (localImage.isPresent()) return resourceImages.show(deviceId, localImage.get(), sceneId);
        Optional<DisplaySessionService.ImageSnapshot> image = sessions.imageSnapshot(deviceId);
        if (image.isPresent()) {
            return replayImage(deviceId, sceneId, image.get());
        }
        Optional<DisplaySessionService.CanvasSnapshot> canvas = sessions.canvasSnapshot(deviceId);
        if (canvas.isPresent()) {
            return replayCanvas(deviceId, sceneId, canvas.get());
        }
        Optional<Map<String, Object>> current = resolver.current(deviceId);
        if (current.isEmpty()) {
            log.warn("无当前主视图快照，规则组无法激活（规则组必须随视图下发）: device={}, sceneId={}",
                    deviceId, sceneId);
            return CompletableFuture.completedFuture(
                    PlatformRequestService.Outcome.failure("no_primary_view"));
        }
        return sendAndRemember(deviceId, current.get(), sceneId)
                .whenComplete((outcome, error) -> {
                    if (error != null) {
                        log.warn("规则组重新激活异常: device={}, sceneId={}, error={}",
                                deviceId, sceneId, error.getMessage());
                    } else if (outcome.ok()) {
                        log.info("规则组已随当前主视图重新激活: device={}, sceneId={}, sectionId={}",
                                deviceId, sceneId, current.get().get("sectionId"));
                    } else {
                        log.warn("规则组重新激活失败: device={}, sceneId={}, error={}",
                                deviceId, sceneId, outcome.error());
                    }
                });
    }

    /** In-memory snapshot for restoring an Agent page after a temporary business/debug page. */
    public record SavedView(Map<String, Object> section, DisplaySessionService.ImageSnapshot image,
                            DisplaySessionService.CanvasSnapshot canvas, DisplaySessionService.ResourceImageSnapshot resourceImage) { }

    public SavedView capture(String deviceId) {
        return new SavedView(resolver.current(deviceId).orElse(null), sessions.imageSnapshot(deviceId).orElse(null),
                sessions.canvasSnapshot(deviceId).orElse(null), sessions.resourceImageSnapshot(deviceId).orElse(null));
    }

    public CompletableFuture<PlatformRequestService.Outcome> restore(String deviceId, String ruleId, SavedView view) {
        if (view.resourceImage() != null) return resourceImages.show(deviceId, view.resourceImage(), ruleId);
        if (view.image() != null) return replayImage(deviceId, ruleId, view.image());
        if (view.canvas() != null) return replayCanvas(deviceId, ruleId, view.canvas());
        if (view.section() != null) return sendAndRemember(deviceId, view.section(), ruleId);
        return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("no_primary_view"));
    }

    private CompletableFuture<PlatformRequestService.Outcome> replayImage(String deviceId, String sceneId,
                                                                           DisplaySessionService.ImageSnapshot image) {
        return display.showImage(deviceId, image.frame(), sceneId, true);
    }

    private CompletableFuture<PlatformRequestService.Outcome> replayCanvas(String deviceId, String sceneId,
                                                                            DisplaySessionService.CanvasSnapshot canvas) {
        DisplaySessionService.CanvasSpec spec = canvas.spec();
        return display.openCanvas(deviceId, spec.width(), spec.height(), spec.paletteSize(),
                        canvas.paletteRgb565(), sceneId)
                .thenApply(open -> {
                    if (open.ok() && !display.sendCanvasFrame(deviceId, canvas.frame())) {
                        return PlatformRequestService.Outcome.failure("not_connected");
                    }
                    return open;
                });
    }

    /** 当前主视图上生效的规则组 id；无视图或未绑定规则组时为空。 */
    public Optional<String> currentPageId(String deviceId) {
        if (sessions.modeOf(deviceId) != DisplaySessionService.ViewMode.SECTION) return Optional.empty();
        return resolver.current(deviceId).map(section -> section.get("pageId")).filter(String.class::isInstance).map(String.class::cast);
    }

    public Optional<String> currentSceneId(String deviceId) {
        return sessions.currentSceneId(deviceId).or(() -> resolver.currentSceneId(deviceId));
    }

    /**
     * 按平台记住的主视图快照**再推一次**（"接着推"）。
     *
     * <p>这是"沿用当前界面"在平台侧的落点：屏幕内容不变，只是需要重新下发一次——</p>
     * <ul>
     *   <li>设备掉线重连后，终端上的业务 UI 可能已经被清掉或与平台不一致（R17：掉线重连按当前部署重新投影）；</li>
     *   <li>某个环节声明"沿用当前"，需要把同一个界面连带它自己的规则组再推一遍（R15：规则组必须随视图下发）。</li>
     * </ul>
     *
     * <p>它**不阻塞调用方**（返回 future）：调用它的人可能是设备的 WebSocket 消息线程
     * （重连补偿就在那条线上），在那里等本设备的下一次回包会把消息处理卡住。</p>
     *
     * <p>平台没有快照时**不猜也不造**：没有界面就没有规则组能挂靠的对象，如实失败。
     * 这里刻意不下发一份自造的占位界面——界面内容属于界面资源域，伪造一份会掩盖
     * "这台设备根本没配界面"这个真实问题。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> republish(String deviceId) {
        return reactivateScene(deviceId, currentSceneId(deviceId).orElse(null));
    }

    /**
     * 丢弃主视图快照。
     *
     * <p>业务被清理（{@code business.reset} / 设备注销）后调用：终端的业务 UI 已被清除，
     * 平台继续留着"N 分钟前下发过什么"只会让后续重推把已经不该存在的界面又推回去。</p>
     */
    public void forget(String deviceId) {
        resolver.forget(deviceId);
        display.forgetNavigation(deviceId);
    }

    // ── 内部 ────────────────────────────────────────────────────────────────

    /**
     * 下发并记住快照。
     *
     * <p>快照只在<b>下发成功</b>后写入：失败时终端上没有新界面，持久化一个未生效的视图会让后续重推
     * 与设备实际状态脱节。</p>
     *
     * <p>{@code section} 不是 Map 时照常下发但不记快照——快照只保存可重推的完整 Section，非 Map
     * 形态无法按 Section 结构规范化。</p>
     */
    private CompletableFuture<PlatformRequestService.Outcome> sendAndRemember(String deviceId, Object section,
                                                                              String sceneId) {
        return display.sendSection(deviceId, section, sceneId);
    }

    public PlatformRequestService.Outcome returnPage(String deviceId, String expectedScene, String expectedPage) {
        return await(display.returnPage(deviceId, expectedScene, expectedPage));
    }

    public void forgetNavigation(String deviceId) { display.forgetNavigation(deviceId); }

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
}
