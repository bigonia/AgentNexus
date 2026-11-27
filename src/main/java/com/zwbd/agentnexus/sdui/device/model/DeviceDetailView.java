package com.zwbd.agentnexus.sdui.device.model;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery.SchemaSurface;

import java.time.LocalDateTime;

/** Application-level composition of persisted device identity and live runtime state. */
public record DeviceDetailView(String deviceId,
                               String name,
                               String notes,
                               String status,
                               String registrationStatus,
                               String board,
                               String protocolVersion,
                               String schemaVersion,
                               String capabilityHash,
                               String capabilitySyncState,
                               boolean businessAllowed,
                               CapabilityManagementQuery.SummaryProjection capabilitySummary,
                               SchemaSurface surface,
                               LocalDateTime connectedAt,
                               String sessionId,
                               Integer connectionCount,
                               Long totalUptimeS,
                               LocalDateTime lastSeenAt,
                               LocalDateTime claimedAt,
                               LocalDateTime createdAt,
                               DeviceTelemetrySummary lastTelemetry) { }
