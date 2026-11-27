package com.zwbd.agentnexus.sdui.device.model;

/** Compact application projection of the latest device telemetry. */
public record DeviceTelemetrySummary(Wifi wifi, Memory memory, Temperature temperature,
                                     Power power, Integer uptimeS, String lastHeartbeatAt) {
    public record Wifi(Integer rssi, String ip) { }
    public record Memory(Integer freeHeapInternal, Integer largestHeapInternal,
                         Integer freeHeapDma, Integer largestHeapDma,
                         Integer freeHeapPsram, Integer largestHeapPsram, Integer freeHeapTotal,
                         Integer fragInternalPct, Integer fragDmaPct, Integer fragPsramPct) { }
    public record Temperature(Double celsius) { }
    public record Power(Boolean supported, Integer batteryMv, Integer batteryPct, Boolean charging,
                        Boolean extPowerPresent, Boolean extPowerCtrl, Boolean extPowerOn) { }
}
