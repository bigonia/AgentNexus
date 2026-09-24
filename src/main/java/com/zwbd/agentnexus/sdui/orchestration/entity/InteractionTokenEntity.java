package com.zwbd.agentnexus.sdui.orchestration.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Data;
import org.hibernate.annotations.CreationTimestamp;

import java.time.LocalDateTime;

/**
 * 平台签发的交互 token（出站 Trigger / 入站 Report 两个方向）。
 *
 * <h2>为什么这张表是**全局表**，而且不带 {@code @TenantId}</h2>
 * <p>因为<b>解析 token 的时候还不知道租户是谁</b>——租户信息本身就是从设备行里读出来的
 * （见 {@code DeviceTenantContext} 的类注释）：</p>
 *
 * <pre>
 * 设备线程（无租户）--token--> 本表（全局）--得到 deviceId--> 查 sdui_device 归属--> 建立租户
 * </pre>
 *
 * <p>若把本表做成租户表，设备线程上的 {@code resolveTrigger} 会一律返回空——
 * 表现为"终端明明把 token 原样回传了，平台却说找不到这个 token"，而 HTTP 侧一切正常。
 * 这类"只在设备线程上坏掉"的缺陷不会在单测里暴露，必须靠端到端对拍发现。</p>
 *
 * <h2>为什么本表**不复制**一份 {@code user_id}</h2>
 * <p>租户的权威来源是 {@code sdui_device.owner_user_id}（经 {@code DeviceTenantContext} 解析）。
 * 在这里再存一列 {@code user_id}，就等于给同一个事实造了第二份拷贝：设备被改归属、或被重新认领之后，
 * 两份不一致，而按 token 建租户的路径会用到<b>那一份过期的</b>。
 * 这类"双份真值"是租户错乱的常见来源，所以宁可不存。</p>
 *
 * <p>安全上是否可接受：token 本身就是随机 30 字符的持有式凭证，谁能出示它就等于谁被授权；
 * 真正的越权风险在 HTTP 面（谁能调部署 / 编辑接口），由控制层的鉴权负责，不由这张表负责。</p>
 */
@Data
@Entity
@Table(name = "sdui_interaction_token",
        indexes = {
                @Index(name = "idx_token_device", columnList = "device_id"),
                @Index(name = "idx_token_deployment", columnList = "deployment_id")
        })
public class InteractionTokenEntity {

    /** token 本身即主键。随机串，不用代理键——代理键会让"token → 行"每次都要多一次索引查找。 */
    @Id
    @Column(length = 64)
    private String token;

    /** {@code TRIGGER}（出站，终端的云端触发）或 {@code REPORT}（入站，平台反查业务上下文）。 */
    @Column(nullable = false, length = 16)
    private String domain;

    @Column(name = "device_id", nullable = false, length = 64)
    private String deviceId;

    /** 平台侧标识：新模型里是环节 key（旧模型是 triggerId）。 */
    @Column(name = "trigger_id", length = 128)
    private String triggerId;

    /**
     * 运行时恢复上下文用的引用：{@code wf:<businessId>:<flowKey>}。
     *
     * <p>决策 D3 要求 token 能定位到 {@code (deploymentId, 环节)}，因此真正参与恢复的是
     * {@link #deploymentId} + {@link #flowKey}；本列保留是为了兼容旧格式的表达与日志排查。</p>
     */
    @Column(name = "context_ref", length = 256)
    private String contextRef;

    /** 冻结的部署 id——重部署即作废旧 token（D3），作废的依据就在这里。 */
    @Column(name = "deployment_id", length = 64)
    private String deploymentId;

    /** 环节 key。 */
    @Column(name = "flow_key", length = 64)
    private String flowKey;

    @CreationTimestamp
    private LocalDateTime issuedAt;

    /** 撤销时间；非空即失效。保留行而不删除，才能回答"这个 token 为什么不管用"。 */
    private LocalDateTime revokedAt;

    public boolean isRevoked() {
        return revokedAt != null;
    }
}
