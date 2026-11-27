package com.zwbd.agentnexus.sdui.v2.display;

import java.util.LinkedHashMap;
import java.util.Map;

/** System-owned one-off screens encoded directly in the v2 Section wire shape. */
public final class V2SystemViews {

    private V2SystemViews() {
    }

    public static Map<String, Object> claimCode(String claimCode) {
        String code = claimCode == null || claimCode.isBlank() ? "------" : claimCode.trim().toUpperCase();
        if (code.length() > 3) {
            code = code.substring(0, 3) + " " + code.substring(3);
        }
        return text("claim_code_screen", "认领码", code,
                "请在管理平台输入此码完成设备认领");
    }

    public static Map<String, Object> claimedSuccess() {
        return text("claimed_success", "认领成功", "✓", "设备已绑定，正在加载业务界面...");
    }

    public static Map<String, Object> deviceDefault() {
        return text("device_default", "设备已就绪", "AgentNexus", "尚未安装业务");
    }

    private static Map<String, Object> text(String id, String title, String value, String detail) {
        Map<String, Object> section = new LinkedHashMap<>();
        section.put("sectionId", id);
        section.put("sectionType", "text_section");
        section.put("fields", Map.of("title", title, "text", value + "\n" + detail));
        return section;
    }
}
