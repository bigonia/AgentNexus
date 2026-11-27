package com.zwbd.agentnexus.sdui.v2.business;

/** A deployment instance is no longer eligible to resume work on the device. */
public record BusinessInstanceRemovedEvent(String deviceId, String deploymentId) {
}
