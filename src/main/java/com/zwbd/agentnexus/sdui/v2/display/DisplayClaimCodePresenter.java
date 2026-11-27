package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.v2.session.ClaimCodePresenter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** Adapts claim-code presentation intent into the v2 section display protocol. */
@Component
@RequiredArgsConstructor
public class DisplayClaimCodePresenter implements ClaimCodePresenter {

    private final PrimaryViewPublisher primaryViewPublisher;

    @Override
    public void show(String deviceId, String claimCode) {
        primaryViewPublisher.publishSection(deviceId, V2SystemViews.claimCode(claimCode));
    }
}
