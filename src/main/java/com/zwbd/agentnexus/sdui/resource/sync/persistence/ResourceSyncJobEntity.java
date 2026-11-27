package com.zwbd.agentnexus.sdui.resource.sync.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@Entity
@Table(name = "sdui_resource_sync_job")
@Getter
@Setter
public class ResourceSyncJobEntity {
    @TenantId
    @Column(name = "user_id", nullable = false, updatable = false, length = 255)
    private String userId;
    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;
    @Column(name = "device_id", nullable = false, length = 64)
    private String deviceId;
    @Column(name = "resource_id", length = 36)
    private String resourceId;
    @Column(name = "kind", nullable = false, length = 16)
    private String kind;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "params", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> params = new LinkedHashMap<>();
    @Column(name = "sha256", length = 64)
    private String sha256;
    @Column(name = "type", length = 32)
    private String type;
    @Column(name = "size")
    private Long size;
    @Column(name = "state", nullable = false, length = 16)
    private String state;
    @Column(name = "phase", length = 16)
    private String phase;
    @Column(name = "safe_offset")
    private Long safeOffset;
    @Column(name = "transfer_id", length = 32)
    private String transferId;
    @Column(name = "connection_generation")
    private Long connectionGeneration;
    @Column(name = "attempt", nullable = false)
    private int attempt;
    @Column(name = "next_attempt_at")
    private LocalDateTime nextAttemptAt;
    @Column(name = "lease_until")
    private LocalDateTime leaseUntil;
    @Column(name = "last_error", length = 256)
    private String lastError;
    @Column(name = "cancel_requested", nullable = false)
    private boolean cancelRequested;
    @Column(name = "cleanup_pending", nullable = false)
    private boolean cleanupPending;
    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
    @Version
    @Column(name = "row_version", nullable = false)
    private long rowVersion;
}
