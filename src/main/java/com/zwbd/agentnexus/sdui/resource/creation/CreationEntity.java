package com.zwbd.agentnexus.sdui.resource.creation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.TenantId;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;

/** Every ID is an immutable content version; editing creates another ID. */
@Entity
@Table(name = "sdui_creation")
@Getter
@Setter
public class CreationEntity {
    @Id
    @Column(length = 36, updatable = false)
    private String id;
    @TenantId
    @Column(name = "user_id", nullable = false, updatable = false)
    private String userId;
    @Column(name = "request_id", nullable = false, length = 128, updatable = false)
    private String requestId;
    @Column(nullable = false, length = 32, updatable = false)
    private String kind;
    @Column(nullable = false, length = 200, updatable = false)
    private String title;
    @Column(nullable = false, length = 64, updatable = false)
    private String sha256;
    @Column(name = "derived_from", length = 36, updatable = false)
    private String derivedFrom;
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb", updatable = false)
    private Map<String, Object> content;
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;
}
