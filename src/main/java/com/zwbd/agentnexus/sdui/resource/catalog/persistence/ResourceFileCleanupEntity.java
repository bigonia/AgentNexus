package com.zwbd.agentnexus.sdui.resource.catalog.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "sdui_resource_file_cleanup")
@Getter
@Setter
public class ResourceFileCleanupEntity {
    @Id
    @Column(name = "id", nullable = false, length = 36)
    private String id;
    @Column(name = "user_id", nullable = false, length = 255)
    private String userId;
    @Column(name = "storage_key", nullable = false, length = 160)
    private String storageKey;
    @Column(name = "attempts", nullable = false)
    private int attempts;
    @Column(name = "next_attempt_at", nullable = false)
    private LocalDateTime nextAttemptAt;
    @Column(name = "last_error", length = 256)
    private String lastError;
    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;
}
