package com.zwbd.agentnexus.sdui.v2.business;

import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionToken;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * token 注册表：两域隔离、撤销语义。
 *
 * <p>两域必须隔离是 01_INTERACTION_MODEL.md §4 的明确要求：上报 token 被误用于
 * {@code business.trigger} 会形成语义错位的递归执行。</p>
 */
class InteractionTokenServiceTest {

    private final InMemoryInteractionTokenStore store = new InMemoryInteractionTokenStore();
    private final InteractionTokenService service = new InteractionTokenService(store);

    @Test
    @DisplayName("触发 token 不能被当作上报 token 解析，反之亦然")
    void keepsDomainsIsolated() {
        String triggerToken = service.issueTriggerToken("dev-1", "platform.trigger");
        String reportToken = service.issueReportToken("dev-1", "button.ok", null, null);

        assertTrue(service.resolveTrigger(triggerToken).isPresent());
        assertTrue(service.resolveReport(reportToken).isPresent());

        assertTrue(service.resolveReport(triggerToken).isEmpty());
        assertTrue(service.resolveTrigger(reportToken).isEmpty());
        assertNotEquals(triggerToken, reportToken);
    }

    @Test
    @DisplayName("token 带方向前缀且长度不超过上限")
    void tokenShape() {
        String triggerToken = service.issueTriggerToken("dev-1", "platform.trigger");
        String reportToken = service.issueReportToken("dev-1", "button.ok", null, null);

        assertTrue(triggerToken.startsWith(InteractionToken.Domain.TRIGGER.prefix()));
        assertTrue(reportToken.startsWith(InteractionToken.Domain.REPORT.prefix()));
        assertTrue(triggerToken.length() <= 48);
        assertTrue(reportToken.length() <= 48);
    }

    @Test
    @DisplayName("重复签发产生不同 token，且都能解析到自己的上下文")
    void issuesUniqueTokens() {
        String first = service.issue(InteractionToken.Domain.REPORT, "dev-1", "button.ok", "dep-a", "flow-a");
        String second = service.issue(InteractionToken.Domain.REPORT, "dev-1", "button.ok", "dep-b", "flow-b");

        assertNotEquals(first, second);
        assertEquals("dep-a", service.resolveReport(first).orElseThrow().deploymentId());
        assertEquals("flow-a", service.resolveReport(first).orElseThrow().flowKey());
        assertEquals("dep-b", service.resolveReport(second).orElseThrow().deploymentId());
        assertEquals("flow-b", service.resolveReport(second).orElseThrow().flowKey());
    }

    @Test
    @DisplayName("retainOnly 撤销该设备其余 token，保留指定项")
    void retainOnlyRevokesTheRest() {
        String keptTrigger = service.issueTriggerToken("dev-1", "platform.trigger");
        String keptReport = service.issueReportToken("dev-1", "button.ok", null, null);
        String staleTrigger = service.issueTriggerToken("dev-1", "platform.trigger");
        String staleReport = service.issueReportToken("dev-1", "button.ok", null, null);
        String otherDevice = service.issueTriggerToken("dev-2", "platform.trigger");

        List<String> revoked = service.retainOnly("dev-1", List.of(keptTrigger, keptReport));

        assertEquals(2, revoked.size());
        assertTrue(service.resolveTrigger(keptTrigger).isPresent());
        assertTrue(service.resolveReport(keptReport).isPresent());
        assertTrue(service.resolveTrigger(staleTrigger).isEmpty());
        assertTrue(service.resolveReport(staleReport).isEmpty());
        // 其他设备的 token 不受影响
        assertTrue(service.resolveTrigger(otherDevice).isPresent());
    }

    @Test
    @DisplayName("revokeAllOfDevice 撤销该设备全部 token")
    void revokeAllOfDevice() {
        String triggerToken = service.issueTriggerToken("dev-1", "platform.trigger");
        String reportToken = service.issueReportToken("dev-1", "button.ok", null, null);
        String otherDevice = service.issueReportToken("dev-2", "button.ok", null, null);

        List<String> revoked = service.revokeAllOfDevice("dev-1");

        assertEquals(2, revoked.size());
        assertTrue(service.resolveTrigger(triggerToken).isEmpty());
        assertTrue(service.resolveReport(reportToken).isEmpty());
        assertTrue(service.resolveReport(otherDevice).isPresent());
        assertEquals(0, service.tokenCountOfDevice("dev-1"));
    }

    @Test
    @DisplayName("未知 token 解析为空，不抛异常")
    void unknownToken() {
        assertTrue(service.resolveTrigger("pt_nope").isEmpty());
        assertTrue(service.resolveReport("rt_nope").isEmpty());
        assertTrue(service.resolveTrigger(null).isEmpty());
        assertTrue(service.resolveReport(null).isEmpty());
        assertFalse(service.resolveTrigger("").isPresent());
    }

    @Test
    @DisplayName("换一个服务实例、共享同一存放处，旧 token 仍可解析——重启恢复的单元形态")
    void tokensSurviveNewServiceInstance() {
        String token = service.issueTriggerToken("dev-1", "flow-a");

        // 平台重启：服务对象重建，但存放处（生产是数据库）保留
        InteractionTokenService restarted = new InteractionTokenService(store);

        assertEquals("flow-a", restarted.resolveTrigger(token).orElseThrow().triggerId());
        assertTrue(restarted.resolveReport(token).isEmpty(), "方向不因重启而串台");
    }

    @Test
    @DisplayName("按部署撤销：同设备换部署后，旧部署 token 失效而新部署不受牵连")
    void revokeByDeployment() {
        String oldToken = service.issue(InteractionToken.Domain.TRIGGER, "dev-1", "flow-a", "dep-1", "flow-a");
        String newToken = service.issue(InteractionToken.Domain.TRIGGER, "dev-1", "flow-a", "dep-2", "flow-a");

        List<String> revoked = service.revokeAllOfDeployment("dep-1");

        assertEquals(List.of(oldToken), revoked);
        assertTrue(service.resolveTrigger(oldToken).isEmpty());
        assertTrue(service.resolveTrigger(newToken).isPresent(), "新部署的 token 不能被旧部署的撤销牵连");
    }

    @Test
    @DisplayName("已撤销的 token 仍占主键，不会被重新签发覆盖")
    void revokedTokenIsNotReused() {
        String token = service.issueTriggerToken("dev-1", "flow-a");
        service.revoke(token);
        String reissued = service.issueTriggerToken("dev-1", "flow-a");

        assertTrue(store.exists(token), "撤销是标记而不是删除，行必须留着");
        assertTrue(service.resolveTrigger(token).isEmpty());
        assertNotEquals(token, reissued, "重新签发不得覆盖已撤销的历史凭据");
        assertTrue(service.resolveTrigger(reissued).isPresent());
    }
}
