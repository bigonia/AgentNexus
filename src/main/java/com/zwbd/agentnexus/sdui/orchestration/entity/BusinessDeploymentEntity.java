package com.zwbd.agentnexus.sdui.orchestration.entity;

import com.zwbd.agentnexus.common.web.JsonMapConverter;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceStatus;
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
 * 部署记录：一次"把某个业务快照装到某几台设备上"的完整事实。
 *
 * <p>它承担 D3 与 R9 要求的三件事：</p>
 *
 * <ol>
 *   <li>**冻结**：{@code businessSnapshot} 与 {@code frozenPlans} 固化定义及每台设备**当时实际收到/被计划执行**的内容。运行时只读这里，
 *       绝不按当前定义重新求值——设备已按旧配置执行，实时求值必然漂移。</li>
 *   <li>**绑定**：{@code slotBindings} 记录这次部署把哪台真机绑到了 {@code local} / {@code target}。
 *       配置期完全不涉及真机（业务模型 §7），绑定只发生在这一刻。</li>
 *   <li>**逐台状态**：{@code deviceStatuses} 按设备分别记成功 / 失败及原因，
 *       **不回滚**（R17 / R19）——一台失败不该把已经装好的那台撤下来。</li>
 * </ol>
 *
 * <p>为什么绑定与状态用 JSON 而不是关系列：一台设备的部署结果里，绑定、下发内容、失败原因三者
 * 形态还在演进，且总是整体读写。拆成列只会让每次调整都变成一次迁移。</p>
 */
@Data
@Entity
@Table(name = "sdui_business_deployment",
        indexes = @Index(name = "idx_biz_deploy_business", columnList = "business_id,status"))
public class BusinessDeploymentEntity {

    @TenantId
    @Column(name = "user_id", updatable = false)
    private String userId;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(length = 64)
    private String id;

    @Column(name = "business_id", nullable = false, length = 64)
    private String businessId;

    @Column(name = "deployment_serial", nullable = false)
    private long deploymentSerial;

    /** 整体状态：{@code active} / {@code stopped} / {@code failed}。逐台明细见 {@code deviceStatuses}。 */
    @Column(nullable = false, length = 24)
    private String status = "active";

    /**
     * 槽位绑定：{@code {"local": "<deviceId>", "target": "<deviceId>"}}。
     *
     * <p>对端按需绑定（R22）：配置里用到了对端才要求绑，否则允许为空。</p>
     */
    @Convert(converter = DeviceBindingsJsonConverter.class)
    @Column(nullable = false, columnDefinition = "text")
    private DeviceBindings slotBindings = new DeviceBindings(null, null);

    /** Complete editable definition as deployed, retained for read-only inspection independent of its source. */
    @Convert(converter = JsonMapConverter.class)
    @Column(name = "business_snapshot", columnDefinition = "text")
    private Map<String, Object> businessSnapshot = new LinkedHashMap<>();

    /**
     * 冻结的运行计划：{@code deviceId → {scenes, flows, entries}}。
     *
     * <p>{@code scenes} 是当时下发的规则组内容，{@code flows} 是各环节冻住的平台步骤，
     * {@code entries} 是该设备上外部触发器与上报 token 的对应关系。三者都是"当时的事实"，
     * 后续编辑定义不会改动它们。</p>
     */
    @Convert(converter = JsonMapConverter.class)
    @Column(nullable = false, columnDefinition = "text")
    private Map<String, Object> frozenPlans = new LinkedHashMap<>();

    /** 逐台部署状态：{@code deviceId → {status, error, appliedConfig?}}。离线 / 被拒都记在这里（R17）。 */
    @Convert(converter = DeviceStatusesJsonConverter.class)
    @Column(nullable = false, columnDefinition = "text")
    private Map<String, DeviceStatus> deviceStatuses = new LinkedHashMap<>();

    @CreationTimestamp
    private LocalDateTime deployedAt;

    /** 卸下时间；为空表示仍然装着。 */
    private LocalDateTime stoppedAt;
}
