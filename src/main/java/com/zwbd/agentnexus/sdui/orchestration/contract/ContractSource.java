package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;

/**
 * 能力的<b>来源</b>（R3 三层）。
 *
 * <p>来源只影响平台内部怎么实现，<b>不进配置</b>（业务模型 §5.1）：用户配的是"平台能做什么"，
 * 不配"由谁提供"。同一个动作名在目录里对应一条契约，它的来源决定平台从哪取实现——但这属于
 * 平台侧装配，编辑器的目录视图与校验都不关心。</p>
 *
 * <p>三层：</p>
 * <ul>
 *   <li>{@link #TERMINAL}：终端原生上报（经 {@link DeviceCapabilities} 投影）。</li>
 *   <li>{@link #PLATFORM}：平台自带实现（本期先做 STT / TTS，开箱可用）。</li>
 *   <li>{@link #EXTERNAL}：外部服务（可替换项，经 provider 调用层）。</li>
 * </ul>
 */
public enum ContractSource {

    /** 终端原生上报的能力。 */
    TERMINAL("terminal"),

    /** 平台自带实现（STT / TTS 默认实现）。 */
    PLATFORM("platform"),

    /** 外部服务（可替换项）。 */
    EXTERNAL("external");

    private final String id;

    ContractSource(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    public static ContractSource fromId(String id) {
        if (id == null) {
            return null;
        }
        for (ContractSource source : values()) {
            if (source.id.equals(id.trim().toLowerCase())) {
                return source;
            }
        }
        return null;
    }
}
