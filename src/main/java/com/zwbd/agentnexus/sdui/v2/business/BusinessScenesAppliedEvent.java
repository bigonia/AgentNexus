package com.zwbd.agentnexus.sdui.v2.business;

import java.util.List;

/**
 * 规则组全量替换成功后的广播。
 *
 * <p>终端接入指南 §5.1：{@code business.scenes.replace} **每次都会取消当前激活组**，因此规则写入
 * 成功后，平台应通过下一次主视图下发重新选择 {@code scene_id}（§12 的推荐恢复顺序也是
 * "先 replace，再发携带 scene_id 的主视图"）。</p>
 *
 * <p>把这件事表达成事件而不是在 {@code BusinessConfigService} 里直接调用下发：其一，
 * {@code business} 域不该知道"当前主视图是什么"，那属于 UI/编排域；其二，重推是一次真实的网络
 * 往返，不该挂在配置写入的成功路径上阻塞调用方。</p>
 *
 * @param deviceId     设备
 * @param configVersion 平台侧版本号
 * @param sceneIds     本次生效的规则组 id，供订阅方判断"当前视图该挂哪个 scene"
 */
public record BusinessScenesAppliedEvent(String deviceId, long configVersion, List<String> sceneIds) {

    public BusinessScenesAppliedEvent {
        sceneIds = sceneIds == null ? List.of() : List.copyOf(sceneIds);
    }

    public boolean hasScenes() {
        return !sceneIds.isEmpty();
    }
}
