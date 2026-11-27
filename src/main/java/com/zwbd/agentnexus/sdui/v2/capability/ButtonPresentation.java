package com.zwbd.agentnexus.sdui.v2.capability;

import java.util.Map;

/** Human-facing button names; protocol events always retain the terminal's original identifiers. */
public final class ButtonPresentation {
    private ButtonPresentation() {}

    public static Map<String, Object> contract() {
        return Map.of("names", Map.of("plus", "A", "pwr", "B", "boot", "C"),
                "defaultShortPress", Map.of("A", "切换选择", "B", "确认", "C", "返回／取消"),
                "eventFormat", "button.<终端原始标识>.<手势>",
                "rule", "A/B/C 是显示名称；绑定和下发使用终端声明的原始事件标识，不使用 button.A/button.B/button.C。默认用途不是能力声明，尤其 C 键的系统保留和可配置性以 device_get_inputs 为准。");
    }

    public static Map<String, String> describe(String event) {
        String[] parts = event.split("\\.");
        if (parts.length != 3 || !parts[0].equals("button")) return Map.of("label", event);
        String name = switch (parts[1]) {
            case "plus" -> "A";
            case "pwr" -> "B";
            case "boot" -> "C";
            default -> null;
        };
        if (name == null) return Map.of("label", event);
        String gesture = switch (parts[2]) {
            case "down" -> "按下";
            case "up" -> "松开";
            case "short_press" -> "短按";
            case "long_press" -> "长按";
            default -> parts[2];
        };
        return Map.of("name", name, "label", name + " 按钮 · " + gesture);
    }
}
