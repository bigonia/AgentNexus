package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.section.SectionPatch;
import com.zwbd.agentnexus.sdui.section.SectionScene;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 主视图发布入口：把平台侧的 UI 产物收敛成单个 Section 并通过 {@code display.section.set} 下发。
 *
 * <p>业务 UI 只有这一条出口。旧实现里每个下发点自己调用
 * 各调用点自行编码场景/补丁，导致"一次下发什么"这件事散在多个调用点；
 * 现在收敛规则归 {@link SectionViewResolver}，下发归 {@link DisplayCommandService}，本类只负责把两者
 * 接起来并处理补丁缺失基底时的回退。</p>
 *
 * <h2>{@code scene_id} 为什么必须从这里走</h2>
 * <p>终端的规则组不能单独激活，只能随一次视图下发原子生效（指南 §5.2）；而
 * {@code business.scenes.replace} 每次都会取消当前激活组（§5.1）。于是平台侧有两条硬要求：</p>
 * <ol>
 *   <li>凡"界面没换"的下发（Patch 合成、变量更新）都要带上原来那个 {@code scene_id}，
 *       否则界面还在、按键却不再响应；</li>
 *   <li>规则被整体替换之后必须重推一次视图，见 {@link #reactivateScene}。</li>
 * </ol>
 * <p>两者都依赖"这块界面上正在生效哪个规则组"这一份状态，因此把它与 Section 快照存在同一处
 * （{@link SectionViewResolver}），而不是让每个调用方各自记。</p>
 *
 * <h2>同步与异步两个入口</h2>
 * <p>{@code publish*} 系列是同步的：调用方（主视图设置、模板预览、UI 变量更新）本就是同步语义，
 * 返回"是否发布成功"比返回 future 更贴合它们的用法。{@link #reactivateScene} 是异步的——它由
 * {@code business.scenes.replace} 的完成回调驱动，那个线程正是设备的 WebSocket 消息线程，
 * 在那里等待本设备的下一次回包会把消息处理卡住（重了就成死等）。</p>
 */
@Slf4j
@Service
public class PrimaryViewPublisher {

    private final DisplayCommandService display;
    private final SectionViewResolver resolver;
    private final V2ProtocolProperties properties;

    public PrimaryViewPublisher(DisplayCommandService display,
                                SectionViewResolver resolver,
                                V2ProtocolProperties properties) {
        this.display = display;
        this.resolver = resolver;
        this.properties = properties;
    }

    /**
     * 把 Scene 的首页 Section 作为主视图下发。
     *
     * @return 是否发布成功
     */
    public boolean publish(String deviceId, SectionScene scene) {
        return publish(deviceId, scene, null);
    }

    /**
     * 把 Scene 的首页 Section 作为主视图下发，并原子激活规则组。
     *
     * @param sceneId 规则组 id；为空表示只换界面、不激活规则组
     */
    public boolean publish(String deviceId, SectionScene scene, String sceneId) {
        return resolver.primaryOf(scene)
                .map(section -> publishSection(deviceId, section, sceneId))
                .orElseGet(() -> {
                    log.warn("Scene 没有可发布的 Section: device={}", deviceId);
                    return false;
                });
    }

    /**
     * 把 Patch 合成为完整 Section 后下发。
     *
     * <p>v2 没有 Section 级增量更新。平台侧缺少当前主视图快照时，补丁无从合成，此时回退为下发
     * {@code fallbackScene} 的首页 Section——比静默失败或报错更接近调用方想要的结果（把界面切过去）。</p>
     *
     * <p>合成结果仍带**原来的** {@code scene_id}：只是字段变了，界面与规则组都没换。</p>
     *
     * @param fallbackScene 合成失败时的完整主视图来源；为 {@code null} 时直接失败
     */
    public boolean publishPatch(String deviceId, SectionPatch patch, SectionScene fallbackScene) {
        return resolver.applyPatch(deviceId, patch)
                .map(section -> publishSection(deviceId, section, resolver.currentSceneId(deviceId).orElse(null)))
                .orElseGet(() -> {
                    if (fallbackScene == null) {
                        log.warn("无可用的主视图基底，Patch 无法下发: device={}", deviceId);
                        return false;
                    }
                    log.info("平台侧无主视图快照，Patch 回退为完整 Section 下发: device={}", deviceId);
                    return publish(deviceId, fallbackScene);
                });
    }

    /** 直接发布一个已收敛的 Section；规则组归属不变。 */
    public boolean publishSection(String deviceId, Map<String, Object> section) {
        return publishSection(deviceId, section, resolver.currentSceneId(deviceId).orElse(null));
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
     * <p>这是 {@code business.scenes.replace} 的必要收尾：替换会把终端的激活组清掉（指南 §5.1），
     * 而规则组只能随视图下发才能生效，所以平台必须把"现在屏幕上是什么"再推一遍，只换
     * {@code scene_id}。屏幕外观不变、规则换掉——这正是"沿用当前界面"的语义
     * （见 BUSINESS_MODEL §8）。</p>
     *
     * <p>没有主视图快照时<b>不猜也不造</b>：没有界面就没有规则组能挂靠的对象，如实失败并记日志。
     * 这里刻意不下发一份自造的占位界面——界面内容属于界面资源域，伪造一份会掩盖"这台设备根本没配
     * 界面"这个真实问题。</p>
     *
     * <p>返回 future 而不是 {@code boolean}：调用方是 {@code scenes.replace} 的完成回调，跑在设备的
     * WebSocket 消息线程上，在那里等本设备的下一次回包会把该连接的消息处理卡住。结果只用于记日志。</p>
     */
    public CompletableFuture<PlatformRequestService.Outcome> reactivateScene(String deviceId, String sceneId) {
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

    /** 当前主视图上生效的规则组 id；无视图或未绑定规则组时为空。 */
    public Optional<String> currentSceneId(String deviceId) {
        return resolver.currentSceneId(deviceId);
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
        return reactivateScene(deviceId, resolver.currentSceneId(deviceId).orElse(null));
    }

    /**
     * 丢弃主视图快照。
     *
     * <p>业务被清理（{@code business.reset} / 设备注销）后调用：终端的业务 UI 已被清除，
     * 平台继续留着"N 分钟前下发过什么"只会让后续重推把已经不该存在的界面又推回去。</p>
     */
    public void forget(String deviceId) {
        resolver.forget(deviceId);
    }

    // ── 内部 ────────────────────────────────────────────────────────────────

    /**
     * 下发并记住快照。
     *
     * <p>快照只在<b>下发成功</b>后写入：失败时终端上没有新界面，记下来会让后续 Patch 在一个不存在的
     * 基底上合成。</p>
     *
     * <p>{@code section} 不是 Map 时照常下发但不记快照——快照是要被 Patch 合成的，非 Map 的形态
     * 合成不了，记下来只会让后续 Patch 在错误的基底上操作。</p>
     */
    private CompletableFuture<PlatformRequestService.Outcome> sendAndRemember(String deviceId, Object section,
                                                                              String sceneId) {
        return display.sendSection(deviceId, section, sceneId).thenApply(outcome -> {
            if (!outcome.ok()) {
                return outcome;
            }
            if (section instanceof Map<?, ?> raw) {
                Map<String, Object> plain = new LinkedHashMap<>();
                raw.forEach((key, value) -> plain.put(String.valueOf(key), value));
                resolver.remember(deviceId, plain, sceneId);
            } else {
                log.debug("非 Map 形态的主视图不进入快照，后续 Patch 将无基底: device={}", deviceId);
            }
            return outcome;
        });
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
}
