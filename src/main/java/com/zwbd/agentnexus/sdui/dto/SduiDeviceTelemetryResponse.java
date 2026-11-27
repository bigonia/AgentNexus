package com.zwbd.agentnexus.sdui.dto;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/** Public telemetry projection without the Hibernate tenant column. */
@Data
@Builder
public class SduiDeviceTelemetryResponse {

    private Long id;
    private String deviceId;
    private Integer wifiRssi;
    private String ip;
    private Double temperature;
    private Integer freeHeapInternal;
    private Integer largestHeapInternal;
    private Integer freeHeapDma;
    private Integer largestHeapDma;
    private Integer freeHeapPsram;
    private Integer largestHeapPsram;
    private Integer freeHeapTotal;
    private Integer fragInternalPct;
    private Integer fragDmaPct;
    private Integer fragPsramPct;
    private Integer uptimeS;
    private Boolean powerSupported;
    private Integer batteryMv;
    private Integer batteryPct;
    private Boolean charging;
    private Boolean extPowerPresent;
    private Boolean extPowerCtrl;
    private Boolean extPowerOn;
    private LocalDateTime createdAt;
}
