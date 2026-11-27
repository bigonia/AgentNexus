package com.zwbd.agentnexus.sdui.v2.business;

/** Device acknowledgement of an instance snapshot resend after connection recovery. */
public record BusinessInstanceSyncEvent(String deviceId, String deploymentId,
                                        boolean confirmed, String error) {
}
