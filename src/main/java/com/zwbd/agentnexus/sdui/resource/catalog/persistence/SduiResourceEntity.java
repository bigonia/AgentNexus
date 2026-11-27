package com.zwbd.agentnexus.sdui.resource.catalog.persistence;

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
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

@Entity
@Table(name = "sdui_resource")
@Getter
@Setter
public class SduiResourceEntity {
    @TenantId
    @Column(name = "user_id", nullable = false, updatable = false, length = 255)
    private String userId;

    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;

    @Column(name = "type", nullable = false, length = 32, updatable = false)
    private String type;

    @Column(name = "sha256", nullable = false, length = 64, updatable = false)
    private String sha256;

    @Column(name = "size", nullable = false, updatable = false)
    private long size;

    @Column(name = "storage_key", nullable = false, length = 160, updatable = false)
    private String storageKey;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "technical_metadata", nullable = false, columnDefinition = "jsonb", updatable = false)
    private Map<String, Object> technicalMetadata = new LinkedHashMap<>();

    @Column(name = "title", nullable = false, length = 200)
    private String title;

    @Column(name = "artist", length = 200)
    private String artist;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "tags", nullable = false, columnDefinition = "jsonb")
    private List<String> tags = new ArrayList<>();

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    @Version
    @Column(name = "row_version", nullable = false)
    private long rowVersion;
}
