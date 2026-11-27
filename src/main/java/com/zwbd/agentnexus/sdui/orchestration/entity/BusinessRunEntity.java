package com.zwbd.agentnexus.sdui.orchestration.entity;

import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;
import com.zwbd.agentnexus.common.web.JsonMapConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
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
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 执行记录：一次交互触发的完整事实，也是 R18 里"**只维护一张简单的执行记录表**"的那张。
 *
 * <p>六列即 R18/M9.1 要求的"谁触发、哪台设备、哪个环节、成功/失败、停在哪一步、时间"。
 * 步骤明细压成 {@code stepSummaries} 一格 JSON，而**不另建步骤表**——R18 明确"不做回放与调试记录"，
 * 建表就会引诱人去写回放；"停在哪一步"一格 JSON 就能回答。</p>
 *
 * <p>保留策略由服务层的"最近 N 条 / N 天"清理承担（R19），不在这里做。</p>
 */
@Data
@Entity
@Table(name = "sdui_business_run",
        indexes = {
                @Index(name = "idx_biz_run_device", columnList = "device_id,started_at"),
                @Index(name = "idx_biz_run_deployment", columnList = "deployment_id")
        })
public class BusinessRunEntity {

    @TenantId
    @Column(name = "user_id", updatable = false)
    private String userId;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(length = 64)
    private String id;

    @Column(name = "business_id", nullable = false, length = 64)
    private String businessId;

    /** 这次执行读的是哪份部署记录——D3 的"运行时只读部署记录"就落在这个外键上。 */
    @Column(name = "deployment_id", length = 64)
    private String deploymentId;

    /** 触发所属的那台设备（{@code local} 槽位绑定的真机）。 */
    @Column(name = "device_id", nullable = false, length = 64)
    private String deviceId;

    /** 环节 key：这一次交互进入了哪个环节。 */
    @Column(name = "flow_key", length = 64)
    private String flowKey;

    /**
     * 触发来源描述：设备交互点（{@code button.pwr.long_press}）、外部方法名（{@code say}）、
     * 或显式初始化触发（{@code initialization}）。
     */
    @Column(name = "trigger_source", length = 128)
    private String triggerSource;

    /** 本次交互的值作用域标识；执行记录与跨续接上下文靠它对上。 */
    @Column(name = "invocation_id", length = 64)
    private String invocationId;

    /** {@code running} / {@code passed} / {@code failed}。 */
    @Column(nullable = false, length = 24)
    private String status = "running";

    /** 停在第几步（下标）；跑完为 {@code null}。R27：任一步失败即中止，所以失败必有值。 */
    @Column(name = "stopped_at_index")
    private Integer stoppedAtIndex;

    /** Platform-step position and age of a suspended recording continuation, null outside suspension. */
    @Column(name = "continuation_position")
    private Integer continuationPosition;

    @Column(name = "continuation_created_at_ms")
    private Long continuationCreatedAtMillis;

    @Column(name = "continuation_kind", length = 32)
    private String continuationKind;

    @Convert(converter = JsonMapConverter.class)
    @Column(name = "continuation_values", columnDefinition = "text")
    private Map<String, Object> continuationValues = new LinkedHashMap<>();

    @Column(name = "stopped_at_action", length = 128)
    private String stoppedAtAction;

    @Column(columnDefinition = "text")
    private String error;

    /** 步骤摘要：{@code [{index, action, target, status, detail}]}，只为回答"停在哪一步"。 */
    @Convert(converter = StepSummariesJsonConverter.class)
    @Column(nullable = false, columnDefinition = "text")
    private Map<String, StepSummary> stepSummaries = new LinkedHashMap<>();

    @CreationTimestamp
    private LocalDateTime startedAt;

    private LocalDateTime completedAt;
}
