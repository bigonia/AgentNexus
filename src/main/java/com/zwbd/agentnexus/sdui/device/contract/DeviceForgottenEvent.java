package com.zwbd.agentnexus.sdui.device.contract;

/** Device ownership was removed; listeners must perform runtime cleanup after commit. */
public record DeviceForgottenEvent(String deviceId) { }
