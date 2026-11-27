package com.zwbd.agentnexus.sdui.v2.session;

/** Published after schema negotiation and applied deployment recovery finish for a device. */
public record DeviceRuntimeReadyEvent(String deviceId, boolean deploymentsRecovered) { }
