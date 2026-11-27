package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.v2.business.BusinessClearedEvent;
import com.zwbd.agentnexus.sdui.orchestration.contract.ScreenOwnership;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;


/**
 * 规则组与主视图的生命周期协调者。
 *
 * <p>它把两件必须成对发生、却分属两个域的事接在一起：</p>
 * <p>实例安装不会重置其他实例或当前主视图；只有业务被全部清理时，界面域丢弃主视图快照。</p>
 *
 * <h2>为什么放在界面域而不是业务域</h2>
 * <p>"当前屏幕上是什么"只有界面域知道（{@link SectionViewResolver} 的快照）。业务域若自己去查，
 * 就得反过来依赖界面域，而界面域已经要依赖业务域的事件类型——两条边会成包环。
 * 因此本组件只处理设备级 reset；实例卸载后的主视图选择由部署服务按剩余主业务重新发布。</p>
 */
@Slf4j
@Component
public class SceneActivationListener {

    private final PrimaryViewPublisher publisher;
    private final ScreenOwnership ownership;

    public SceneActivationListener(PrimaryViewPublisher publisher, ScreenOwnership ownership) {
        this.publisher = publisher;
        this.ownership = ownership;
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
