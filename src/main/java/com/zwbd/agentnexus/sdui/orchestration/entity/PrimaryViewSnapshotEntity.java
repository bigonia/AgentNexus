package com.zwbd.agentnexus.sdui.orchestration.entity;

import com.zwbd.agentnexus.common.web.JsonMapConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Data;
import org.hibernate.annotations.UpdateTimestamp;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 主视图快照：**设备此刻屏幕上是什么**（业务模型 §15.7 第 2 条硬约束）。
 *
 * <h2>为什么它必须留存而不是放内存</h2>
 * <p>"沿用当前界面"这条语义（R15 / 业务模型 §4）要求平台知道设备当前显示的是什么，否则换环节时
 * 就没有可"重推"的对象。而设备掉线、平台重启都不会让屏幕上那份内容消失——它是**设备侧的事实**，
 * 平台忘了它并不等于设备也忘了。内存实现会让"重启后接着推"变成"重启后推不出来"。</p>
 *
 * <p>第二重理由来自 v2 的硬约束：规则组**不能单独激活**，只能随一次视图下发原子生效，
 * 而每次 {@code business.scenes.replace} 都会取消当前激活组。于是"替换规则后重推视图"
 * 必须携带**同一个** {@code scene_id}——它只能从这个快照里读出来。</p>
 *
 * <h2>为什么这张表是设备作用域的全局表</h2>
 * <p>与 {@link InteractionTokenEntity} 同因：它的键就是 {@code deviceId}，且**写入方是设备线程**
 * （下发主视图、合成 Patch 都在设备消息线程上）。做成租户表会让设备线程一读就空，
 * 于是"界面还在、按键却不响应"。列 {@code user_id} 的语义与 {@code sdui_device.owner_user_id} 一致。</p>
 *
 * <h2>为什么没有"视图模式"这一列</h2>
 * <p>屏幕切到 Image / Canvas 时行被**直接删除**，而不是改成另一种模式再留着：那两种模式下不存在
 * "可重推的 Section"，留一行 mode=IMAGE 的空壳只会让"沿用当前"多出一个必须判空的中间状态。
 * 于是"有没有行"就等于"屏幕上是不是 Section"，一个事实一个表示。</p>
 */
@Data
@Entity
@Table(name = "sdui_business_primary_view")
public class PrimaryViewSnapshotEntity {

    @Id
    @Column(name = "device_id", length = 64)
    private String deviceId;

    /** 归属用户。无 {@code @TenantId}，理由见类注释。 */
    @Column(name = "user_id", length = 64)
    private String userId;

    /** 当前主视图的完整 Section：{@code {sectionId, sectionType, fields}}。 */
    @Convert(converter = JsonMapConverter.class)
    @Column(nullable = false, columnDefinition = "text")
    private Map<String, Object> section = new LinkedHashMap<>();

    /**
     * 这块界面上正在生效的规则组 id；为空表示"视图生效但没有激活任何规则组"。
     *
     * <p>这是"重推视图该带哪个 {@code scene_id}"的唯一真值来源——不记就只剩"猜一个"这条路。</p>
     */
    @Column(name = "scene_id", length = 64)
    private String sceneId;

    @UpdateTimestamp
    private LocalDateTime updatedAt;
}
