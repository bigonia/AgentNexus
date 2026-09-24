package com.zwbd.agentnexus.sdui.orchestration.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;

import java.time.LocalDateTime;

/** 最近一次触发所归属的业务环节；独立于 Section/Image/Canvas 的视图快照。 */
@Data
@Entity
@Table(name = "sdui_screen_ownership")
public class ScreenOwnershipEntity {

    @Id
    @Column(name = "device_id", length = 64)
    private String deviceId;

    /** 设备所属用户；此表不启用 Hibernate 租户过滤，因为设备消息线程没有租户上下文。 */
    @Column(name = "user_id", length = 64)
    private String userId;

    @Column(name = "business_id", nullable = false, length = 128)
    private String businessId;

    @Column(name = "deployment_id", nullable = false, length = 64)
    private String deploymentId;

    @Column(name = "business_version", nullable = false)
    private int businessVersion;

    @Column(name = "flow_key", nullable = false, length = 128)
    private String flowKey;

    @Column(name = "trigger_source", length = 128)
    private String triggerSource;

    @Column(name = "triggered_at", nullable = false)
    private LocalDateTime triggeredAt;
}
