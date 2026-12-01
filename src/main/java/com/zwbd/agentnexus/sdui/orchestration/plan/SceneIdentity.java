package com.zwbd.agentnexus.sdui.orchestration.plan;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Stable scene identity shared by compilation and runtime view activation. */
public final class SceneIdentity {
    private SceneIdentity() { }

    public static String pageId(String businessId, String uiKey) { return "page-" + idForFlow(businessId, uiKey).substring(3); }
    public static String menuId(String flowKey) { return idForFlow(flowKey).substring(3); }

    public static String idForUi(String uiKey) {
        return "ui-" + idForFlow(uiKey).substring(3);
    }

    public static String idForUi(String businessId, String uiKey) {
        return "ui-" + idForFlow(businessId, uiKey).substring(3);
    }

    public static String idForFlow(String flowKey) {
        return hash(flowKey == null ? "" : flowKey);
    }

    public static String idForFlow(String businessId, String flowKey) {
        String namespace = businessId == null ? "" : businessId;
        String key = flowKey == null ? "" : flowKey;
        return hash(namespace + "\u0000" + key);
    }

    private static String hash(String source) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(source.getBytes(StandardCharsets.UTF_8));
            return "sc-" + HexFormat.of().formatHex(digest).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
