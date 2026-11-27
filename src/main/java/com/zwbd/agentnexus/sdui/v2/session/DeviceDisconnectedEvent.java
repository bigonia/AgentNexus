package com.zwbd.agentnexus.sdui.v2.session;

/** Published only when the current connection for a device is actually detached. */
public record DeviceDisconnectedEvent(String deviceId) {
}
