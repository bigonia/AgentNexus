package com.zwbd.agentnexus.sdui.orchestration.entity;

import com.zwbd.agentnexus.common.web.JsonMapConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.TenantId;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 当前可编辑业务定义；已部署运行内容保存在独立部署快照中。
 *
 * <p>当前配置使用环节模型的 {@code devices / uis / flows / mirror}（见 {@code BusinessDefinition}）。
 * 编排列仍是一份通用 JSON——模型还在演进，把它拆成关系列会让每次字段调整
 * 都变成一次迁移。</p>
 *
 */
@Data
@Entity
@Table(name = "sdui_business_definition")
public class BusinessDefinitionEntity {

    @TenantId
    @Column(name = "user_id", updatable = false)
    private String userId;

    /**
     * 主键**就是业务标识**（配置里的 {@code "id"}，如 {@code biz_walkie}），不是代理键。
     *
     * <p>为什么不生成 UUID：部署记录按 {@code businessId} 关联来源定义
     * （{@code sdui_business_deployment.business_id}），
     * 再插一个代理键只会让每次"按业务 id 找定义"多一次索引跳转，并且给同一份定义造出两个名字
     * ——两个名字迟早会被其中一条路径写成不一致。</p>
     *
     * <p>业务标识由编辑器生成（{@code biz_} 前缀 + 短随机串），一经创建不再改动：
     * 改名走 {@code name} 列，换标识等于换一份业务。</p>
     */
    @Id
    @Column(length = 64)
    private String id;

    @Column(nullable = false, length = 128)
    private String name;

    /** 定义状态：{@code draft} / {@code published}。部署运行不回读当前定义。 */
    @Column(nullable = false, length = 24)
    private String status = "draft";

    /**
     * 内部编辑修订号，仅用于乐观并发保护；部署快照不引用它，也不保留其历史。
     */
    @Column(name = "version", nullable = false)
    private Integer editRevision = 1;

    /** 环节模型的配置 JSON，形态见 {@code BusinessDefinitionCodec}。 */
    @Convert(converter = JsonMapConverter.class)
    @Column(nullable = false, columnDefinition = "text")
    private Map<String, Object> definition = new LinkedHashMap<>();

    /** 来源：{@code api}（调试 API）/ {@code editor}（结构化编辑器）。 */
    @Column(nullable = false, length = 32)
    private String source = "api";

    @CreationTimestamp
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;
}
