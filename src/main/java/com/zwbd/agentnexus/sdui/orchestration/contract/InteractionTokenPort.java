package com.zwbd.agentnexus.sdui.orchestration.contract;

import java.util.Optional;

/** Token operations required by orchestration, independent of token persistence and protocol implementation. */
public interface InteractionTokenPort {

    String issueExternalCredential(String deviceId, String businessId, String deploymentId);

    String rotateExternalCredential(String deviceId, String businessId, String deploymentId);

    Optional<TokenContext> resolveExternal(String token);

    Optional<TokenContext> resolveReport(String token);

    record TokenContext(String deviceId, String triggerId, String deploymentId, String flowKey) {
    }
}
