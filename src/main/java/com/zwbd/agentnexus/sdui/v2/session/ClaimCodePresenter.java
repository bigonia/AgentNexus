package com.zwbd.agentnexus.sdui.v2.session;

/** Port for presenting an unclaimed device's one-time claim code after protocol readiness. */
public interface ClaimCodePresenter {
    void show(String deviceId, String claimCode);
}
