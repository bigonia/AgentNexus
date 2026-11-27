package com.zwbd.agentnexus.sdui.dto;

/** Typed compact telemetry view shared by device inventory and detail responses. */
public record DeviceTelemetrySummary(Wifi wifi,
                                     Memory memory,
                                     Temperature temperature,
                                     Power power,
                                     Integer uptimeS,
                                     String lastHeartbeatAt) {

    public static DeviceTelemetrySummary from(SduiDeviceTelemetryResponse telemetry) {
        if (telemetry == null) {
            return null;
        }
        return new DeviceTelemetrySummary(
                new Wifi(telemetry.getWifiRssi(), telemetry.getIp()),
                new Memory(telemetry.getFreeHeapInternal(), telemetry.getLargestHeapInternal(),
                        telemetry.getFreeHeapDma(), telemetry.getLargestHeapDma(),
                        telemetry.getFreeHeapPsram(), telemetry.getLargestHeapPsram(),
                        telemetry.getFreeHeapTotal(), telemetry.getFragInternalPct(),
                        telemetry.getFragDmaPct(), telemetry.getFragPsramPct()),
                new Temperature(telemetry.getTemperature()),
                new Power(telemetry.getPowerSupported(), telemetry.getBatteryMv(), telemetry.getBatteryPct(),
                        telemetry.getCharging(), telemetry.getExtPowerPresent(),
                        telemetry.getExtPowerCtrl(), telemetry.getExtPowerOn()),
                telemetry.getUptimeS(), telemetry.getCreatedAt() == null
                        ? null : telemetry.getCreatedAt().toString());
    }

    public record Wifi(Integer rssi, String ip) { }

    public record Memory(Integer freeHeapInternal, Integer largestHeapInternal,
                         Integer freeHeapDma, Integer largestHeapDma,
                         Integer freeHeapPsram, Integer largestHeapPsram,
                         Integer freeHeapTotal, Integer fragInternalPct,
                         Integer fragDmaPct, Integer fragPsramPct) { }

    public record Temperature(Double celsius) { }

    public record Power(Boolean supported, Integer batteryMv, Integer batteryPct,
                        Boolean charging, Boolean extPowerPresent,
                        Boolean extPowerCtrl, Boolean extPowerOn) { }
}
