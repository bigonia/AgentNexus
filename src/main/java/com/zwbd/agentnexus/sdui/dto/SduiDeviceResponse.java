package com.zwbd.agentnexus.sdui.dto;

import lombok.Builder;
import lombok.Data;

import java.time.LocalDateTime;

/** Public device projection; excludes persistence ownership, claim secrets, and legacy capability columns. */
@Data
@Builder
public class SduiDeviceResponse {

    private String deviceId;
    private String name;
    private String status;
    private String registrationStatus;
    private String notes;
    private LocalDateTime connectedAt;
    private String sessionId;
    private Integer connectionCount;
    private Long totalUptimeS;
    private LocalDateTime lastSeenAt;
    private LocalDateTime claimedAt;
    private LocalDateTime createdAt;
}
