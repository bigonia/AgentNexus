package com.zwbd.agentnexus.sdui.v2.display;

import java.util.Map;
import java.util.Optional;

/**
 * 主视图快照的存放处。
 *
 * <h2>为什么是接口而不是直接一个 {@code Map}</h2>
 * <p>快照必须**留存**（R9 / R15）："沿用当前界面"要求平台知道设备此刻屏幕上是什么，
 * 而设备掉线、平台重启都不会让屏幕上那份内容消失。放在 {@code ConcurrentHashMap} 里，
 * 重启后"当前视图"会凭空变成"没有视图"，<b>沿用当前</b>就没有可重推的对象了。</p>
 *
 * <h2>为什么接口留在本包、实现放在别的包</h2>
 * <p>{@code v2} 是协议层，不该知道持久化细节；实现（JPA）放在编排模块里。
 * 方向是单向的：实现依赖本接口，本包不依赖实现，因此不会形成包环。</p>
 *
 * <h2>实现方必须注意</h2>
 * <p>读写都发生在<b>设备消息线程</b>上，那个线程没有租户（见 {@code DeviceTenantContext}）。
 * 实现不能把落库做成"按当前租户过滤"的租户表，否则设备线程一读就空——
 * 表现为"界面还在、按键却不响应"，而 HTTP 侧全部正常。</p>
 */
public interface PrimaryViewStore {

    /**
     * 一份已留存的主视图。
     *
     * @param section 当前主视图的完整 Section：{@code {sectionId, sectionType, fields}}
     * @param sceneId 这块界面上生效的规则组；{@code null} = 视图生效但未激活任何规则组
     */
    record Snapshot(Map<String, Object> section, String sceneId) {
    }

    /** 当前快照；没有（或屏幕已不是 Section）时返回空。 */
    Optional<Snapshot> find(String deviceId);

    /**
     * 记住设备当前主视图。
     *
     * @param sceneId {@code null} 表示"视图生效但不激活规则组"（指南 §5.2）——
     *                此时必须把旧的规则组归属**一起清掉**，因为终端的现实就是"没有激活组"
     */
    void save(String deviceId, Map<String, Object> section, String sceneId);

    /** 丢弃快照：设备断开、业务清理、或屏幕不再是 Section（切到 Image / Canvas）时调用。 */
    void delete(String deviceId);
}
