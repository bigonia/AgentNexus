package com.zwbd.agentnexus.sdui.v2;

import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenPort;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionToken;
import com.zwbd.agentnexus.sdui.v2.business.InteractionTokenService;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** Maps token registry operations and records to orchestration's token port. */
@Component
public class V2InteractionTokenAdapter implements InteractionTokenPort {

    private final InteractionTokenService tokens;

    public V2InteractionTokenAdapter(InteractionTokenService tokens) {
        this.tokens = tokens;
    }

    @Override
    public String issueExternalCredential(String deviceId, String businessId, String deploymentId) {
        return tokens.issueExternalCredential(deviceId, businessId, deploymentId);
    }

    @Override
    public String rotateExternalCredential(String deviceId, String businessId, String deploymentId) {
        return tokens.rotateExternalCredential(deviceId, businessId, deploymentId);
    }

    @Override
    public Optional<TokenContext> resolveExternal(String token) {
        return tokens.resolveExternal(token).map(V2InteractionTokenAdapter::map);
    }

    @Override
    public Optional<TokenContext> resolveReport(String token) {
        return tokens.resolveReport(token).map(V2InteractionTokenAdapter::map);
    }

    private static TokenContext map(InteractionToken token) {
        return new TokenContext(token.deviceId(), token.triggerId(), token.deploymentId(), token.flowKey());
    }
}
