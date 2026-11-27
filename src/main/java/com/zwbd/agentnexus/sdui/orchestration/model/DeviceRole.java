package com.zwbd.agentnexus.sdui.orchestration.model;

/**
 * 设备槽位。业务模型只有两个槽位：本机（必填锚点）与对端（可选）。
 *
 * <p>见 [业务模型](../../../../../../../../docs/sdui/BUSINESS_MODEL.md) §7：模型是两两交互，
 * 不做多终端协同。任意多个角色的旧 {@code slots} 由此收敛为两个。</p>
 */
public enum DeviceRole {

    /** 本机：配置里的"谁"，必填锚点。 */
    LOCAL("local"),

    /** 对端：可选，用到时才需要绑定。 */
    TARGET("target");

    private final String id;

    DeviceRole(String id) {
        this.id = id;
    }

    /** 配置与 wire 里使用的字面量。 */
    public String id() {
        return id;
    }

    /**
     * 解析槽位名。
     *
     * @return 空值 / 空白按 {@link #LOCAL}——"单设备时省略 owner，默认本机"（§7）
     */
    public static DeviceRole fromId(String id) {
        if (id == null || id.isBlank()) {
            return LOCAL;
        }
        return switch (id.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "local" -> LOCAL;
            case "target" -> TARGET;
            default -> throw new IllegalArgumentException("不支持的设备槽位: " + id);
        };
    }
}
