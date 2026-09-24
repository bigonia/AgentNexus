package com.zwbd.agentnexus.sdui.orchestration.model;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 设备槽位声明：{@code "devices": {"local": {}, "target": {}}}。
 *
 * <p>槽位在**配置期不带任何内容**——它只声明"这个业务会不会用到对端"。真正绑定哪台真机在**部署时**
 * 决定（实体 {@code slotBindings}），配置期完全不涉及能力（业务模型 §7）。</p>
 *
 * @param local  本机，必填锚点
 * @param target 对端，可选；用到时才需要绑定
 */
public record DeviceSlots(boolean local, boolean target) {

    /** 单设备形态：最常见的形态，对端相关的东西全部不出现。 */
    public static final DeviceSlots LOCAL_ONLY = new DeviceSlots(true, false);

    /** 双设备形态：两端交互。 */
    public static final DeviceSlots LOCAL_AND_TARGET = new DeviceSlots(true, true);

    public static DeviceSlots of(boolean local, boolean target) {
        return new DeviceSlots(local, target);
    }

    /** 是否声明了本机——M4 用它报"本机必填"。 */
    public boolean declaresLocal() {
        return local;
    }

    /** 是否声明了对端——M4 用它做**条件式校验**（R22），M5 用它判镜像是否自动失效（R23）。 */
    public boolean declaresTarget() {
        return target;
    }

    /** 单设备形态：镜像自动失效（R23）。 */
    public boolean isSingleDevice() {
        return !target;
    }

    public Set<DeviceRole> roles() {
        Set<DeviceRole> roles = new LinkedHashSet<>();
        if (local) {
            roles.add(DeviceRole.LOCAL);
        }
        if (target) {
            roles.add(DeviceRole.TARGET);
        }
        return roles;
    }
}
