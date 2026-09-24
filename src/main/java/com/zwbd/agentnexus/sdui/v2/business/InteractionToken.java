package com.zwbd.agentnexus.sdui.v2.business;

import java.time.LocalDateTime;

/**
 * 一枚平台签发的交互 token 及其全部业务上下文。
 *
 * <p>它是 token 的**权威形态**：既用于内存注册表的返回，也是落库行的投影
 * （见 {@code InteractionTokenStore}）。二者共用同一个类型，是为了避免"运行时看到一种形状、
 * 数据库里是另一种形状"——那种分裂在排查"重启后 token 解析不出来"时最费时间。</p>
 *
 * <h2>两个方向必须分域</h2>
 * <p>{@code 01_INTERACTION_MODEL.md} §3 / §4 定义的方向相反的两类 token</p>
 * <pre>
 * 出站  platform.trigger(token)             平台生成 → 终端匹配后执行预设序列
 * 入站  platform.interaction.report(token)  平台生成 → 终端原样上报 → 平台反查业务上下文
 * </pre>
 * <p>二者字段形式相同，但<b>不隐含递归关系</b>：若共用一张表，一个上报 token 被误用于
 * {@code business.trigger} 会造成语义错位的递归执行。因此 {@link #domain()} 是解析的一等条件，
 * 而不是可以事后补的标签。</p>
 *
 * @param domain       方向，见 {@link Domain}
 * @param token        不透明串，带方向前缀
 * @param deviceId     签发对象设备（所有 token 都是设备作用域的）
 * @param triggerId    平台侧标识：新模型里是环节 key，旧模型里是触发器 id
 * @param contextRef   平台内部引用（如 {@code wf:<businessId>:<flowKey>}），终端不感知
 * @param deploymentId 冻结的部署 id；D3 规定重部署即作废旧 token
 * @param flowKey      环节 key；运行时恢复靠 {@code deploymentId + flowKey} 而不是 triggerId
 * @param issuedAt     签发时间
 * @param revokedAt    撤销时间；非空即失效。<b>撤销是标记而不是删除</b>——
 *                     "找不到"与"已作废"是两个不同的结论，删了就答不出后者
 */
public record InteractionToken(
        Domain domain,
        String token,
        String deviceId,
        String triggerId,
        String contextRef,
        String deploymentId,
        String flowKey,
        LocalDateTime issuedAt,
        LocalDateTime revokedAt) {

    /** token 方向。前缀是运维排查用的，不参与任何业务判定。 */
    public enum Domain {

        /** 云端 Trigger，下发给终端用于匹配绑定。 */
        TRIGGER("pt_"),

        /** 业务交互上报，终端原样回传。 */
        REPORT("rt_"),

        /**
         * 对外凭据：**交给业务使用方**（外部系统），用来发起一次外部触发器调用。
         *
         * <h2>为什么它必须是第三个方向，而不是复用 TRIGGER</h2>
         * <p>终端手里那些 {@code TRIGGER} token 的生命周期由**全量配置替换**管理：
         * 每次 {@code business.scenes.replace} 成功后，平台会把"没在这次下发里出现的 token"全部撤销
         * （旧配置的 token 不应再能被触发）。对外凭据不随配置下发，因此一旦混进同一域，
         * 用户每改一次配置就会把业务使用方手里的凭据**静默作废**——现象是"业务跑着跑着，外部系统调不通了"，
         * 而设备侧一切正常。</p>
         *
         * <p>反过来，把终端 token 当对外凭据用也不行：那等于把"能遥控这台设备某条规则"的能力
         * 交给业务使用方。两个方向分开，任何一侧的解析都不会接受另一侧的凭据。</p>
         */
        EXTERNAL("xc_");

        private final String prefix;

        Domain(String prefix) {
            this.prefix = prefix;
        }

        public String prefix() {
            return prefix;
        }

        /** 按落库的字符串还原方向；未知或为空返回 {@code null}（由调用方决定是报错还是跳过）。 */
        public static Domain of(String name) {
            if (name == null || name.isBlank()) {
                return null;
            }
            for (Domain domain : values()) {
                if (domain.name().equalsIgnoreCase(name.trim())) {
                    return domain;
                }
            }
            return null;
        }
    }

    public boolean isRevoked() {
        return revokedAt != null;
    }

    /** 派生出"已撤销"的副本。撤销是状态变更而不是删除，因此保留原始签发时间。 */
    public InteractionToken revokedAt(LocalDateTime at) {
        return new InteractionToken(domain, token, deviceId, triggerId, contextRef,
                deploymentId, flowKey, issuedAt, at);
    }
}
