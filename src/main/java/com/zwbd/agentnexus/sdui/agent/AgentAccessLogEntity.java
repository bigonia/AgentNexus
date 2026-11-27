package com.zwbd.agentnexus.sdui.agent;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.TenantId;

import java.time.LocalDateTime;

/**
 * Agent 接入的简单审计日志（AGENT_ACCESS_DESIGN §3.6）。
 *
 * <p>记录"时间、账号、目标设备、操作名称、结果及失败原因"；参数只记摘要，
 * 不保存凭据与文件二进制。保留策略留待实施阶段确定（本期只增不清）。</p>
 */
@Data
@Entity
@Table(name = "sdui_agent_access_log",
        indexes = @Index(name = "idx_agent_access_log_tenant_time", columnList = "user_id,created_at"))
public class AgentAccessLogEntity {

    @TenantId
    @Column(name = "user_id", updatable = false)
    private String userId;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(length = 64)
    private String id;

    /** 目标设备。设备不存在（未认领/不属本账号）时也如实记录提交的设备标识。 */
    @Column(name = "device_id", length = 64)
    private String deviceId;

    /** 操作名：speak / tone / play_audio / light / light_off / show_page / show_image / draw_canvas / preview_canvas。 */
    @Column(name = "operation", nullable = false, length = 32)
    private String operation;

    /** 请求发起的入口：http / mcp。 */
    @Column(name = "entry", nullable = false, length = 16)
    private String entry;

    @Column(name = "ok", nullable = false)
    private boolean ok;

    /** 稳定错误名（如 device_offline / invalid_value / unsupported / timeout / internal_error）。 */
    @Column(name = "error", length = 64)
    private String error;

    /** 给调用方读的失败原因。 */
    @Column(name = "reason", columnDefinition = "text")
    private String reason;

    /** 参数摘要 JSON：键与量级，不存凭据与文件二进制（文本截断、二进制只记字节数）。 */
    @Column(name = "params_summary", columnDefinition = "text")
    private String paramsSummary;

    @CreationTimestamp
    @Column(name = "created_at")
    private LocalDateTime createdAt;
}
