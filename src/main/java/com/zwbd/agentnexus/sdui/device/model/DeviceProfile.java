package com.zwbd.agentnexus.sdui.device.model;

import java.time.LocalDateTime;

/** Application-level device profile; excludes tenant ownership and claim credentials. */
public record DeviceProfile(String deviceId, String name, String status, String registrationStatus, String notes,
                            LocalDateTime connectedAt, String sessionId, Integer connectionCount,
                            Long totalUptimeS, LocalDateTime lastSeenAt, LocalDateTime claimedAt,
                            LocalDateTime createdAt) { }
