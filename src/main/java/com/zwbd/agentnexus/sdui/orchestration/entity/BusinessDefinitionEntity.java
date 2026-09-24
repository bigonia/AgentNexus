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
 * 业务定义（**当前版本**）——R9 落库清单的第一项。
 *
 * <p>取代旧节点图实体 {@code NodeWorkflowDefinitionEntity}：形态从"节点 + 边 + 任意多槽位"换成
 * 环节模型的 {@code devices / uis / flows / mirror}（见 {@code BusinessDefinition}）。
 * 编排列仍是一份通用 JSON，理由与旧实体相同——模型还在演进，把它拆成关系列会让每次字段调整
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
     * <p>为什么不生成 UUID：部署记录与版本快照都按 {@code businessId} 引用定义
     * （{@code sdui_business_definition_version.business_id}、{@code sdui_business_deployment.business_id}），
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

    /** 定义状态：{@code draft} / {@code published}。部署读的是**版本快照**，不是这里。 */
    @Column(nullable = false, length = 24)
    private String status = "draft";

    /**
     * 当前版本号，从 1 开始，每次保存自增。
     *
     * <p>部署记录冻结的是 {@code (businessId, version)}（D3），因此这个号必须**单调递增且不被复用**：
     * 一旦复用，"这份部署当时跑的是哪一版定义"就再也答不出来。</p>
     */
    @Column(nullable = false)
    private Integer version = 1;

    /** 环节模型的配置 JSON，形态见 {@code BusinessDefinitionCodec}。 */
    @Convert(converter = JsonMapConverter.class)
    @Column(nullable = false, columnDefinition = "text")
    private Map<String, Object> definition = new LinkedHashMap<>();

    /** 来源：{@code api} / {@code migrate}（旧模型迁移而来）。 */
    @Column(nullable = false, length = 32)
    private String source = "api";

    @CreationTimestamp
    private LocalDateTime createdAt;

    @UpdateTimestamp
    private LocalDateTime updatedAt;
}
