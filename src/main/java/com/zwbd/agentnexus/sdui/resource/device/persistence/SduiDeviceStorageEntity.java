package com.zwbd.agentnexus.sdui.resource.device.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Entity
@Table(name = "sdui_device_storage")
@Getter
@Setter
public class SduiDeviceStorageEntity {
    @TenantId
    @Column(name = "user_id", nullable = false, updatable = false, length = 255)
    private String userId;
    @Id
    @Column(name = "storage_id", nullable = false, length = 36)
    private String storageId;
    @Column(name = "device_id", nullable = false, length = 64)
    private String deviceId;
    @Column(name = "state", nullable = false, length = 24)
    private String state;
    @Column(name = "supported", nullable = false)
    private boolean supported;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "limits", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> limits = new LinkedHashMap<>();
    @Column(name = "capacity_bytes")
    private Long capacityBytes;
    @Column(name = "free_bytes")
    private Long freeBytes;
    @Column(name = "inventory_generation")
    private Long inventoryGeneration;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "inventory_items", nullable = false, columnDefinition = "jsonb")
    private List<Map<String, Object>> inventoryItems = List.of();
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "pending_transfer", columnDefinition = "jsonb")
    private Map<String, Object> pendingTransfer;
    @Column(name = "pending_transfer_known", nullable = false)
    private boolean pendingTransferKnown;
    @Column(name = "connection_generation", nullable = false)
    private long connectionGeneration;
    @Column(name = "observation_revision", nullable = false)
    private long observationRevision;
    @Column(name = "verified_at")
    private LocalDateTime verifiedAt;
    @Column(name = "valid", nullable = false)
    private boolean valid;
    @Column(name = "last_error", length = 256)
    private String lastError;
    @Version
    @Column(name = "row_version", nullable = false)
    private long rowVersion;
}
