package com.zwbd.agentnexus.sdui.orchestration.entity;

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
 * 业务定义的**版本快照**：{@code (businessId, version)} → 不可变的配置副本。
 *
 * <h2>为什么"当前定义"与"版本快照"必须分开</h2>
 * <p>D3 的结论是**部署即冻结**：平台步骤只读部署记录，编辑定义**不自动生效**。
 * 于是"这份部署当时跑的是哪一版定义"必须能被回答，而且答案不能随定义被继续编辑而变化。</p>
 *
 * <p>只留一张"当前定义"表是不够的：编辑会覆盖它，v3 的部署再也找不到 v3 的配置。
 * 把部署记录里冻结**整份定义**塞进部署表也不够——同一版本部署到多台设备时会被复制多份，
 * 而"这一版定义长什么样"本来只有一个答案。</p>
 *
 * <p>所以：这张表按 {@code (businessId, version)} 存不可变副本，部署记录只引用版本号。
 * 两者合起来才满足 D3 的"冻结"与 R9 的"定义与版本"。</p>
 */
@Data
@Entity
@Table(name = "sdui_business_definition_version",
        indexes = @Index(name = "idx_biz_def_ver", columnList = "business_id,version", unique = true))
public class BusinessDefinitionVersionEntity {

    @TenantId
    @Column(name = "user_id", updatable = false)
    private String userId;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(length = 64)
    private String id;

    @Column(name = "business_id", nullable = false, length = 64)
    private String businessId;

    @Column(nullable = false)
    private Integer version;

    @Column(nullable = false, length = 128)
    private String name;

    /** 该版本的完整配置副本，写入后不再变动。 */
    @Convert(converter = JsonMapConverter.class)
    @Column(nullable = false, columnDefinition = "text")
    private Map<String, Object> definition = new LinkedHashMap<>();

    @CreationTimestamp
    private LocalDateTime createdAt;
}
