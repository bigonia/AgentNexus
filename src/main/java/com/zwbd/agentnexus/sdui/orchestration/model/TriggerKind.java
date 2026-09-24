package com.zwbd.agentnexus.sdui.orchestration.model;

/**
 * 触发器类型。三种触发器的**唯一区别是"谁激活环节"**（业务模型 §3.1）。
 *
 * <p>本期只提供前两种：{@code platform_source}（定时任务这类）目前没有业务需要，只留方向、不写进配置。</p>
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
    EXTERNAL("external");

    private final String id;

    TriggerKind(String id) {
        this.id = id;
    }

    public String id() {
        return id;
    }

    /** 未知 / 空值一律按 {@link #DEVICE}，与旧配置只支持按键的现状一致。 */
    public static TriggerKind fromId(String id) {
        return EXTERNAL.id.equalsIgnoreCase(id == null ? null : id.trim()) ? EXTERNAL : DEVICE;
    }
}
