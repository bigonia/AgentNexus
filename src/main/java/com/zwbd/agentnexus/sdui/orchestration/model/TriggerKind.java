package com.zwbd.agentnexus.sdui.orchestration.model;

/**
 * 触发器类型。三种触发器的**唯一区别是"谁激活环节"**（业务模型 §3.1）。
 *
 * <p>支持设备、外部调用和初始化；{@code platform_source}（定时任务这类）目前没有业务需要，不写进配置。</p>
 */
public enum TriggerKind {

    /**
     * 设备触发器：由设备上的**本地信号**（按键这类）激活，**没有值**。
     *
     * <p>它必须"长在"某个界面上（否则规则不激活），因此配置里额外带
     * <b>挂在哪个界面 + 哪个交互点</b>，且必须随界面下发到设备。</p>
     */
    DEVICE("device"),

    /**
     * 外部触发器：由一次云端调用激活，配置里只有**名称 + 交给环节的值**。
     *
     * <p>平台隐含的续接触发也属于这一类，但它**不对用户暴露**，
     * 编译为 {@code platform.callback} 步骤而不是触发器定义（业务模型 §5.2）。</p>
     */
    EXTERNAL("external"),

    /** 首次部署、设为主业务与重连恢复时由平台触发；可选且业务内唯一。 */
    INITIALIZATION("initialization");

    private final String id;

    TriggerKind(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    /** 配置中的触发器种类必须明确且受支持；未知值不得被误解释为设备触发器。 */
    public static TriggerKind fromId(String id) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("触发器 kind 不能为空");
        }
        return switch (id.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "device" -> DEVICE;
            case "external" -> EXTERNAL;
            case "initialization" -> INITIALIZATION;
            default -> throw new IllegalArgumentException("不支持的触发器 kind: " + id);
        };
    }
}
