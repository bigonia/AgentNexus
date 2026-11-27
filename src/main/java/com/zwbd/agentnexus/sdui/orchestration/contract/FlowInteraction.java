package com.zwbd.agentnexus.sdui.orchestration.contract;

/** Orchestration event raised after a device reports a platform-issued interaction token. */
public record FlowInteraction(String deviceId, String token) {
}
