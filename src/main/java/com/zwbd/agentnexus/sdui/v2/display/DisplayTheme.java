package com.zwbd.agentnexus.sdui.v2.display;

import java.util.Map;
import java.util.Set;

/** Command Schema 9 native template colors, encoded as RGB24 integers. */
public final class DisplayTheme {
    private static final Set<String> COLORS = Set.of("background", "primary", "muted", "accent");

    private DisplayTheme() {}

    public static void validate(Map<String, Object> colors) {
        if (colors == null || !colors.keySet().equals(COLORS)) {
            throw new IllegalArgumentException("主题必须且只能包含 background、primary、muted、accent");
        }
        for (String key : COLORS) {
            Object raw = colors.get(key);
            if (!(raw instanceof Number value) || !Double.isFinite(value.doubleValue())
                    || value.doubleValue() != Math.rint(value.doubleValue())
                    || value.doubleValue() < 0 || value.doubleValue() > 0xffffff) {
                throw new IllegalArgumentException(key + " 必须为 0–16777215 的 RGB24 整数");
            }
        }
        double background = luminance(((Number) colors.get("background")).intValue());
        for (String key : Set.of("primary", "muted", "accent")) {
            double foreground = luminance(((Number) colors.get(key)).intValue());
            double contrast = (Math.max(background, foreground) + 0.05)
                    / (Math.min(background, foreground) + 0.05);
            if (contrast < 4.5) {
                throw new IllegalArgumentException(key + " 与背景的对比度必须至少为 4.5");
            }
        }
    }

    private static double luminance(int rgb) {
        return 0.2126 * linear((rgb >>> 16) & 255)
                + 0.7152 * linear((rgb >>> 8) & 255) + 0.0722 * linear(rgb & 255);
    }

    private static double linear(int channel) {
        double value = channel / 255.0;
        return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
    }
}
