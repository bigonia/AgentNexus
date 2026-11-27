package com.zwbd.agentnexus.sdui.device.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;

@Data
@Entity
@Table(name = "sdui_device")
public class SduiDevice {

    @Column(name = "user_id")
    private String ownerUserId = "";

    @Id
    @Column(name = "device_id", length = 64)
    private String deviceId;

    @Column(nullable = false, length = 100)
    private String name = "unknown-device";

    @Column(nullable = false, length = 16)
    private String status = "ONLINE";

    private LocalDateTime lastSeenAt;

    // ── Connection tracking ──
    private LocalDateTime connectedAt;
    @Column(length = 128)
    private String sessionId;
    private Integer connectionCount = 0;
    @Column(name = "total_uptimes")
    private Long totalUptimeS = 0L;

    @Column(nullable = false, length = 24)
    private String registrationStatus = "CLAIMED";

    private LocalDateTime claimedAt;

    @Column(length = 500)
    private String notes;

    @CreationTimestamp
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;
}
