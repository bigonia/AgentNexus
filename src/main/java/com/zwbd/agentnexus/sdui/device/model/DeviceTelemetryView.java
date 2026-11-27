package com.zwbd.agentnexus.sdui.device.model;

import java.time.LocalDateTime;

/** Application projection of one persisted telemetry sample. */
public record DeviceTelemetryView(Long id, String deviceId, Integer wifiRssi, String ip, Double temperature,
                                  Integer freeHeapInternal, Integer largestHeapInternal,
                                  Integer freeHeapDma, Integer largestHeapDma,
                                  Integer freeHeapPsram, Integer largestHeapPsram, Integer freeHeapTotal,
                                  Integer fragInternalPct, Integer fragDmaPct, Integer fragPsramPct,
                                  Integer uptimeS, Boolean powerSupported, Integer batteryMv, Integer batteryPct,
                                  Boolean charging, Boolean extPowerPresent, Boolean extPowerCtrl,
                                  Boolean extPowerOn, LocalDateTime createdAt) { }
