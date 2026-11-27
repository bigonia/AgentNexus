package com.zwbd.agentnexus.sdui.agent;

import java.util.Locale;

/** Failure does not prove that a device action did not happen. */
public final class AgentOutcome {
    private AgentOutcome() { }

    public static boolean unknown(String code, Object detail) {
        String value = ((code == null ? "" : code) + " " + (detail == null ? "" : detail)).toLowerCase(Locale.ROOT);
        return value.contains("timeout") || value.contains("unknown") || value.contains("unconfirmed")
                || value.contains("interrupted") || value.contains("超时") || value.contains("未确认")
                || value.contains("结果不明") || value.contains("状态不明");
    }
}
