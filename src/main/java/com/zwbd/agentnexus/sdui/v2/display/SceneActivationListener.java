package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.v2.business.BusinessClearedEvent;
import com.zwbd.agentnexus.sdui.v2.business.BusinessScenesAppliedEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * 规则组与主视图的生命周期协调者。
 *
 * <p>它把两件必须成对发生、却分属两个域的事接在一起：</p>
 * <ul>
 *   <li>业务域广播"规则被整体替换了" → 界面域重推当前视图，把规则重新挂上去；</li>
 *   <li>业务域广播"业务被清理了" → 界面域丢掉主视图快照。</li>
 * </ul>
 *
 * <h2>为什么需要"重推"这一步</h2>
 * <p>指南 §5.1：{@code business.scenes.replace} <b>每次都会取消当前激活组</b>；而 §5.2 规定规则组
 * 只能随一次视图下发原子生效。两条合起来意味着——替换规则之后，设备上"界面还在、按键全不响应"。
 * 平台必须再推一次视图，只换 {@code scene_id}。这是终端的硬约束，不是平台可以选择的优化。</p>
 *
 * <h2>为什么放在界面域而不是业务域</h2>
 * <p>"当前屏幕上是什么"只有界面域知道（{@link SectionViewResolver} 的快照）。业务域若自己去查，
 * 就得反过来依赖界面域，而界面域已经要依赖业务域的事件类型——两条边会成包环。
 * 因此 {@code BusinessConfigService} 只负责如实广播"规则换了"，重推由掌握当前视图的一侧执行，
 * 见 {@link #onScenesApplied}。</p>
 *
 * <h2>该激活哪一个规则组</h2>
 * <p>优先沿用当前界面上原来那个：{@code scenes.replace} 是"同一业务换了份规则"，界面对应的规则组
 * 通常没变，沿用即得"屏幕外观不变、规则换掉"。原来的 id 已不在新规则集里（例如设备换绑了工作流）
 * 时，退回"本次只有一个规则组就用它"。两个条件都不满足就<b>不猜</b>——猜错会把 A 业务的规则挂到
 * B 业务的界面上，比不激活更难排查。</p>
 *
 * <h2>已知限制</h2>
 * <p>重推只覆盖 Section 主视图。屏幕上是 Image / Canvas 时，重新激活规则组需要连同帧会话的
 * 分辨率与调色板一起重开（指南 §6.2），而平台侧这份状态归 {@code DisplaySessionService}，
 * 尚未与规则组打通。当前不会因此出错：切到 Image / Canvas 时 Section 快照已被作废
 * （见 {@code DisplayCommandService#beginImage}），这里只会走"无快照 → 跳过并记 WARN"这条路径，
 * 而不是拿一份过时的 Section 去覆盖正在显示的图像。</p>
 */
@Slf4j
@Component
public class SceneActivationListener {

    private final PrimaryViewPublisher publisher;
    private final ScreenOwnershipStore ownership;

    public SceneActivationListener(PrimaryViewPublisher publisher, ScreenOwnershipStore ownership) {
        this.publisher = publisher;
        this.ownership = ownership;
    }

    /**
     * 规则集被全量替换后，把当前界面推一遍以重新激活规则组。
     *
     * <p>提交到 {@link PrimaryViewPublisher#reactivateScene} 的 future 不参与等待：本方法跑在
     * {@code business.scenes.replace} 的完成回调线程上（也就是该设备的 WebSocket 消息线程），
     * 在那里等本设备的下一次回包会把消息处理卡住。</p>
     */
    @EventListener
    public void onScenesApplied(BusinessScenesAppliedEvent event) {
        String deviceId = event.deviceId();
        List<String> sceneIds = event.sceneIds();
        if (deviceId == null) {
            return;
        }
        if (sceneIds.isEmpty()) {
            // {"scenes":[]} 是合法的"清空全部规则组"（TERMINAL_CONTRACT §业务配置）。
            // 没有规则组就没有需要挂到界面上的东西，终端此时的行为是"界面在、无规则"。
            log.info("规则集被替换为空，无需重新激活主视图: device={}, version={}",
                    deviceId, event.configVersion());
            return;
        }

        Optional<String> remembered = publisher.currentSceneId(deviceId);
        String sceneId = remembered.filter(sceneIds::contains).orElse(null);
        if (sceneId == null) {
            if (sceneIds.size() > 1) {
                log.warn("当前界面没有可沿用的规则组，且本次替换了 {} 个规则组，无法判断该激活哪一个；"
                                + "主视图未重推（终端上将没有生效的规则组）: device={}, sceneIds={}",
                        sceneIds.size(), deviceId, sceneIds);
                return;
            }
            sceneId = sceneIds.get(0);
            log.info("当前界面未绑定规则组，改用本次唯一的规则组: device={}, sceneId={}", deviceId, sceneId);
        } else {
            log.info("沿用当前界面原有的规则组: device={}, sceneId={}", deviceId, sceneId);
        }

        publisher.reactivateScene(deviceId, sceneId);
    }

    /**
     * 业务被清理后丢弃主视图快照。
     *
     * <p>{@code business.reset} 会清除终端的业务 UI，平台侧那份"N 分钟前下发过什么"随之失效。
     * 留着它，下一次"规则替换后重推"就会把一个已经不该存在的界面重新推回设备。</p>
     *
     * <p>刻意<b>不</b>在这里下发任何"默认页"：设备默认页与业务无关（BUSINESS_BUILDING R16），
     * 属于平台设备首页的职责，不该由业务清理这条路径顺手决定。</p>
     */
    @EventListener
    public void onBusinessCleared(BusinessClearedEvent event) {
        publisher.forget(event.deviceId());
        ownership.clear(event.deviceId());
        log.info("业务已清理，主视图快照一并丢弃: device={}, reason={}", event.deviceId(), event.reason());
    }
}
