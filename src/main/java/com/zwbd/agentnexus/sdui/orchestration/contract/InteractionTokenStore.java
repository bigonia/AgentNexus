package com.zwbd.agentnexus.sdui.orchestration.contract;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * 交互 token 的存放处（R9 / R25：token 必须跨重启留存）。
 *
 * <h2>为什么 token 必须落库</h2>
 * <p>token 是平台与终端之间"这次交互属于哪一段业务"的<b>唯一凭据</b>：终端只原样回传它，
 * 平台靠它反查 {@code deploymentId + flowKey} 才能续接。若它只活在内存里，平台一重启，
 * 终端手里那些仍然有效的 token 全部变成"未登记"——现象是终端照常上报，平台一律丢弃，
 * 而设备连接看起来完好无损。这类故障不重启就永远看不见。</p>
 *
 * <h2>为什么这个接口不做租户过滤</h2>
 * <p><b>解析 token 的时候还不知道租户是谁</b>——租户信息本身就是从这一行（或设备行）读出来的。
 * 这与 {@code sdui_device} 的处境完全一样。因此实现必须是**全局作用域**，不做 {@code @TenantId}：
 * 做成租户表会让设备线程上的解析一律返回空，表现为"终端明明把 token 原样回传了，平台却说找不到"，
 * 而 HTTP 侧一切正常。</p>
 *
 * <p>越权风险不在这里：token 是随机长串的持有式凭证，能出示它就等于被授权；真正需要鉴权的是
 * HTTP 面的部署 / 编辑接口，由控制层负责。</p>
 */
public interface InteractionTokenStore {

    /** 记下一枚新签发的 token。同名 token 已存在时由实现决定覆盖或拒绝——见 {@link #exists}。 */
    void save(InteractionToken token);

    /**
     * 该 token 是否已经存在（<b>含已撤销的</b>）。
     *
     * <p>签发时用它避免主键碰撞。必须包含已撤销的行：token 是主键，覆盖一行已撤销的记录
     * 会让历史凭据被悄悄"复活"，或让审计记录消失。</p>
     */
    boolean exists(String token);

    /** 按 token 取值；不存在**或已撤销**时返回空。 */
    Optional<InteractionToken> findLive(String token);

    /**
     * 按部署与环节正向查一枚有效上报 token，用于把菜单项的 {@code @flowKey} 占位替换成
     * 终端会上报的 {@code platform.interaction.report} token。
     */
    Optional<InteractionToken> findLiveReport(String deviceId, String deploymentId, String flowKey);

    /**
     * 撤销该设备除 {@code keep} 之外的全部有效 token，返回被撤销的 token。
     *
     * <p>{@code keep} 为空表示"全部撤销"。全量配置原子替换成功后走这里——旧配置的 token
     * 不应再能被触发或上报。</p>
     *
     * <p><b>只作用于终端面的两个方向</b>（TRIGGER / REPORT）。{@link InteractionToken.Domain#EXTERNAL}
     * 是交给业务使用方的对外凭据，**不随配置下发**，因此不能被"配置替换"这条生命周期顺手作废：
     * 那样用户每改一次配置，外部系统手里的凭据就静默失效一次，而设备侧看不出任何异常。
     * 需要连对外凭据一起撤销时用 {@link #revokeAllOfDevice(String)}。</p>
     */
    List<String> revokeAllOfDeviceExcept(String deviceId, Collection<String> keep);

    /**
     * 撤销该设备**全部**有效 token，含对外凭据。
     *
     * <p>用于 {@code business.reset} 与卸下：设备上这个业务整体不存在了，
     * 那么"谁能往这台设备上发这个业务"的凭据也必须一起失效。</p>
     */
    List<String> revokeAllOfDevice(String deviceId);

    /** 撤销单枚 token。不存在时静默返回（幂等）。 */
    void revoke(String token);

    /**
     * 撤销某个部署签发的全部 token。
     *
     * <p>D3：部署即冻结版本、重部署即作废旧 token。按部署撤销比按设备撤销更精确——
     * 同一设备可能刚换过部署，此时旧部署的 token 必须失效，而新部署的不能受牵连。</p>
     */
    List<String> revokeAllOfDeployment(String deploymentId);

    /** Revoke deployment tokens except the tokens in the newly installed instance snapshot. */
    List<String> revokeAllOfDeploymentExcept(String deploymentId, Collection<String> keep);

    /** Revoke only external caller credentials for a deployment, leaving terminal protocol tokens intact. */
    List<String> revokeExternalOfDeployment(String deploymentId);


    /** 该设备当前有效 token 数（两个方向合计）。 */
    long countLiveOfDevice(String deviceId);

    /** 某方向当前有效 token 总数。仅用于诊断与测试断言。 */
    long countLiveByDomain(InteractionToken.Domain domain);
}
