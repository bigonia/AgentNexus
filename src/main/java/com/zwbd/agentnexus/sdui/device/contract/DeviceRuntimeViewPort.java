package com.zwbd.agentnexus.sdui.device.contract;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery.SchemaSurface;

import java.util.Optional;

/** Read-only projection of live terminal runtime state used by device-management views. */
public interface DeviceRuntimeViewPort {

    RuntimeView viewOf(String deviceId);

    record RuntimeView(boolean online, Optional<String> board, String capabilitySyncState,
                       String protocolVersion, String schemaVersion, String capabilityHash,
                       boolean businessAllowed, CapabilityManagementQuery.SummaryProjection capabilitySummary,
                       SchemaSurface surface) {
        public RuntimeView {
            board = board == null ? Optional.empty() : board;
        }
    }
}
