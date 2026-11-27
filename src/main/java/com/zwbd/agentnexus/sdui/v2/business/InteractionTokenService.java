package com.zwbd.agentnexus.sdui.v2.business;

import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionToken;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenStore;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * 不透明 token 注册表。
 *
 * <p>01_INTERACTION_MODEL.md §3 与 §4 定义了方向相反的两类 token，二者"可以采用相同的字段形式，
 * 但分别属于当前配置中的上报 Response 和云端 Trigger，不隐含递归关系"。</p>
 *
 * <pre>
 * 出站  platform.trigger(token)          平台生成 → 终端匹配后执行预设序列
 * 入站  platform.interaction.report(token) 平台生成 → 终端原样上报 → 平台反查业务上下文
 * </pre>
 *
 * <p>两条路径使用**相互独立**的注册项与不同前缀。这是刻意的设计（见
 * {@code 12_DESIGN_NOTES.md} §4.5）：若共用一张表，一个上报 token 被误用于 {@code business.trigger}
 * 会造成语义错位的递归执行。</p>
 *
 * <h2>本类只负责"造 token 与判定方向"，不负责留存在哪里</h2>
 * <p>存放交给 {@link InteractionTokenStore}（生产是 JPA，测试是内存）。这样做的直接理由：
 * token 必须跨平台重启留存（R25），而"怎么存"与"怎么生成、怎么按方向解析"是两件事——
 * 混在一起写，内存版就成了唯一实现，重启后终端手里的 token 全部作废，
 * 而现象只是"连接正常、上报被丢弃"，极难与协议问题区分。</p>
 *
 * <p>token 长度上限来自 {@code V2ProtocolProperties#getMaxTokenLength()}，对应 §4「有长度上限」。
 * 具体格式属平台侧临时假设（缺口 G15）。</p>
 */
@Slf4j
@Component
public class InteractionTokenService {

    private static final char[] ALPHABET = "0123456789abcdefghijklmnopqrstuvwxyz".toCharArray();
    private static final int BODY_LENGTH = 24;

    /** 主键碰撞时的重试上限。24 字符 36 进制下碰撞概率可忽略，这里只是防御性上界。 */
    private static final int MAX_GENERATE_ATTEMPTS = 8;

    private final InteractionTokenStore store;
    private final SecureRandom random = new SecureRandom();

    public InteractionTokenService(InteractionTokenStore store) {
        this.store = store;
    }

    public String issueTriggerToken(String deviceId, String triggerId) {
        return issue(InteractionToken.Domain.TRIGGER, deviceId, triggerId, null, null);
    }

    public String issueTriggerToken(String deviceId, String triggerId, String deploymentId) {
        return issue(InteractionToken.Domain.TRIGGER, deviceId, triggerId, deploymentId, null);
    }

    public String issueReportToken(String deviceId, String triggerId, String deploymentId, String flowKey) {
        return issue(InteractionToken.Domain.REPORT, deviceId, triggerId, deploymentId, flowKey);
    }

    /**
     * 签发一枚**对外凭据**：交给业务使用方（外部系统），用来发起一次外部触发器调用。
     *
     * <p>它是设备作用域的持有式凭证，同时带 {@code deploymentId}——D3 要求"重部署即作废旧 token"，
     * 而外部调用恰恰是**从平台外面**来的：若凭据不绑定部署，一个已经卸下的业务仍然可以被调起来，
     * 平台却只能按"设备上现在装着什么"去猜该进哪个环节。</p>
     *
     * <p>凭据**不随业务配置下发**，因此不参与"配置替换即撤销旧 token"那条生命周期
     * （见 {@link InteractionTokenStore#revokeAllOfDeviceExcept}）。</p>
     *
     * @param businessId 部署的业务；记进 {@code triggerId} 便于排查"这枚凭据属于哪个业务"
     */
    public String issueExternalCredential(String deviceId, String businessId, String deploymentId) {
        return issue(InteractionToken.Domain.EXTERNAL, deviceId, businessId, deploymentId, null);
    }

    /** Issue a fresh external credential and atomically revoke the deployment's previous external credentials. */
    @Transactional
    public String rotateExternalCredential(String deviceId, String businessId, String deploymentId) {
        store.revokeExternalOfDeployment(deploymentId);
        return issueExternalCredential(deviceId, businessId, deploymentId);
    }

    /**
     * 签发一枚 token，并把它连同业务上下文一起记下。
     *
     * <p>{@code deploymentId} / {@code flowKey} 由调用方在已经知道部署时填入（D3：token 要能定位到
     * {@code (deploymentId, 环节)}）。在知道之前留空是**如实的**——不猜一个占位值，
     * 那会让"token 指向哪个环节"看起来已经确定，实际是编的。</p>
     */
    public String issue(InteractionToken.Domain domain, String deviceId, String triggerId,
                        String deploymentId, String flowKey) {
        String token = generate(domain);
        store.save(new InteractionToken(domain, token, deviceId, triggerId,
                deploymentId, flowKey, java.time.LocalDateTime.now(), null));
        return token;
    }

    /** 解析云端 Trigger token；不存在、已撤销或方向不符时返回空。 */
    public Optional<InteractionToken> resolveTrigger(String token) {
        return resolve(token, InteractionToken.Domain.TRIGGER);
    }

    /** 解析上报 token；不存在、已撤销或方向不符时返回空。 */
    public Optional<InteractionToken> resolveReport(String token) {
        return resolve(token, InteractionToken.Domain.REPORT);
    }

    /** 解析对外凭据；不存在、已撤销或方向不符时返回空。 */
    public Optional<InteractionToken> resolveExternal(String token) {
        return resolve(token, InteractionToken.Domain.EXTERNAL);
    }

    /**
     * 按方向解析。
     *
     * <p>方向是**一等条件**而不是事后校验：一处放行就能让上报 token 被当作云端触发使用，
     * 形成语义错位的递归执行（§4.5）。所以这里在取行之后立刻筛方向，不给调用方"忘了检查"的机会。</p>
     */
    private Optional<InteractionToken> resolve(String token, InteractionToken.Domain expected) {
        return store.findLive(token).filter(found -> found.domain() == expected);
    }

    /** 撤销指定 token（两个方向都尝试）。幂等。 */
    public void revoke(String token) {
        store.revoke(token);
    }

    public void revokeAll(Collection<String> tokens) {
        if (tokens == null) {
            return;
        }
        tokens.forEach(store::revoke);
    }

    /**
     * 只保留给定 token，撤销该设备其余全部 token。
     *
     * <p>用于全量配置原子替换成功后：旧配置的 token 不应再能被触发或上报。</p>
     */
    public List<String> retainOnly(String deviceId, List<String> keepTokens) {
        return store.revokeAllOfDeviceExcept(deviceId, keepTokens == null ? List.of() : keepTokens);
    }

    /** 撤销某设备全部 token（含对外凭据）。用于 {@code business.reset}。 */
    public List<String> revokeAllOfDevice(String deviceId) {
        return store.revokeAllOfDevice(deviceId);
    }

    /** 撤销某个部署签发的全部 token。D3：重部署即作废旧 token。 */
    public List<String> revokeAllOfDeployment(String deploymentId) {
        return store.revokeAllOfDeployment(deploymentId);
    }

    public List<String> retainOnlyOfDeployment(String deploymentId, List<String> keepTokens) {
        return store.revokeAllOfDeploymentExcept(deploymentId, keepTokens == null ? List.of() : keepTokens);
    }

    public int triggerTokenCount() {
        return (int) store.countLiveByDomain(InteractionToken.Domain.TRIGGER);
    }

    public int reportTokenCount() {
        return (int) store.countLiveByDomain(InteractionToken.Domain.REPORT);
    }

    public int tokenCountOfDevice(String deviceId) {
        return (int) store.countLiveOfDevice(deviceId);
    }

    /**
     * 生成不透明串。
     *
     * <p>重试条件是"该 token 已存在"，**包含已撤销的行**：token 是主键，覆盖一行已撤销的记录
     * 会让历史凭据被悄悄复活，或让审计记录消失。</p>
     */
    private String generate(InteractionToken.Domain domain) {
        for (int attempt = 0; attempt < MAX_GENERATE_ATTEMPTS; attempt++) {
            StringBuilder sb = new StringBuilder(domain.prefix());
            for (int i = 0; i < BODY_LENGTH; i++) {
                sb.append(ALPHABET[random.nextInt(ALPHABET.length)]);
            }
            String token = sb.toString().toLowerCase(Locale.ROOT);
            if (!store.exists(token)) {
                return token;
            }
        }
        // 走到这里说明随机源或存放处有问题，静默返回一个可能碰撞的 token 会让两段业务互相串台
        throw new IllegalStateException("无法生成唯一交互 token，请检查 token 存放处");
    }
}
