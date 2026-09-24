package com.zwbd.agentnexus.sdui.v2.business;

import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.sim.SimulatedLcd085Device;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 业务配置编排：准备、校验、全量下发、清理与触发。
 *
 * <p>守住两条不变量：① token 只由平台签发，终端自造的 token 一律不受理；② 本地生效状态只在终端
 * 确认成功后才改变，失败必须把刚签发的 token 全部撤销——否则注册表里会留下永远不会被使用的 token，
 * 而它们看起来和有效 token 完全一样。</p>
 *
 * <p>能力侧用 mock：真的协商路径由 {@code CapabilityRegistryV2Test} 覆盖，这里只关心编排逻辑。</p>
 */
class BusinessConfigServiceTest {

    private static final String DEVICE = "dev-1";

    private final V2ProtocolProperties properties = new V2ProtocolProperties();

    private CapabilityRegistryV2 capabilities;
    private InteractionTokenService tokens;
    private PlatformRequestService requests;
    private ApplicationEventPublisher publisher;
    private InMemoryActiveBusinessSource restoredConfigs;
    private BusinessConfigService service;

    @BeforeEach
    void setUp() {
        capabilities = mock(CapabilityRegistryV2.class);
        when(capabilities.schemaFor(DEVICE)).thenReturn(Optional.of(SimulatedLcd085Device.SCHEMA));
        when(capabilities.businessAllowed(DEVICE)).thenReturn(true);

        tokens = new InteractionTokenService(new InMemoryInteractionTokenStore());
        restoredConfigs = new InMemoryActiveBusinessSource();
        requests = mock(PlatformRequestService.class);
        publisher = mock(ApplicationEventPublisher.class);
        when(requests.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));

        service = new BusinessConfigService(capabilities, new BusinessConfigValidator(properties),
                tokens, requests, properties, publisher, restoredConfigs);
    }

    /**
     * 一份需要平台注入 token 的草稿配置。
     *
     * <p>规则组 id 取终端接入指南 §5.1 示例里的 {@code dashboard}，让 wire 形态与文档可逐字对照。</p>
     */
    private static BusinessConfig draft() {
        return new BusinessConfig(DEVICE, 0L, List.of(
                new BusinessScene("dashboard", List.of(
                        new TriggerBinding("button.pwr.short_press", TriggerSource.PHYSICAL, null, List.of(
                                ResponseStep.of("audio.record.start"),
                                ResponseStep.of(V2Names.ACTION_PLATFORM_REPORT))),
                        new TriggerBinding("platform.trigger", TriggerSource.PLATFORM, null, List.of(
                                ResponseStep.of("audio.record.stop")))))));
    }

    private Object captureReplaceBody() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(requests).send(eq(DEVICE), eq(V2Names.BUSINESS_SCENES_REPLACE), captor.capture());
        return captor.getValue();
    }

    // ── prepare ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("准备阶段为云端 Trigger 与上报 Response 注入 token，并分配配置版本号")
    void prepareInjectsTokensAndVersion() {
        BusinessConfigService.Prepared prepared = service.prepare(DEVICE, draft());

        BusinessScene scene = prepared.config().findScene("dashboard");
        assertNotNull(scene);
        assertEquals(2, scene.bindings().size());

        TriggerBinding physical = scene.bindings().get(0);
        assertEquals(TriggerSource.PHYSICAL, physical.source());
        assertNull(physical.token(), "物理 Trigger 不应有 token");
        assertTrue(String.valueOf(physical.responses().get(1).params().get("token")).startsWith("rt_"));

        TriggerBinding platformBinding = scene.bindings().get(1);
        assertEquals(TriggerSource.PLATFORM, platformBinding.source());
        assertTrue(platformBinding.token().startsWith("pt_"));

        assertTrue(prepared.config().configVersion() > 0);
        assertEquals(2, prepared.issuedTokens().size(), "1 个云端 trigger token + 1 个上报 token");
    }

    @Test
    @DisplayName("准备阶段不改变规则组划分")
    void prepareKeepsSceneGrouping() {
        BusinessConfig twoScenes = new BusinessConfig(DEVICE, 0L, List.of(
                new BusinessScene("a", List.of(
                        new TriggerBinding("button.pwr.short_press", TriggerSource.PHYSICAL, null,
                                List.of(ResponseStep.of("audio.record.start"))))),
                new BusinessScene("b", List.of(
                        new TriggerBinding("button.plus.short_press", TriggerSource.PHYSICAL, null,
                                List.of(ResponseStep.of("audio.record.stop")))))));

        BusinessConfig prepared = service.prepare(DEVICE, twoScenes).config();

        assertEquals(List.of("a", "b"), prepared.scenes().stream().map(BusinessScene::id).toList());
    }

    @Test
    @DisplayName("同一个 triggerId 出现在不同规则组时，各自得到独立的上报 token")
    void sameTriggerInDifferentScenesGetsDistinctReportTokens() {
        BusinessConfig twoScenes = new BusinessConfig(DEVICE, 0L, List.of(
                new BusinessScene("a", List.of(
                        new TriggerBinding("button.pwr.short_press", TriggerSource.PHYSICAL, null,
                                List.of(ResponseStep.of(V2Names.ACTION_PLATFORM_REPORT))))),
                new BusinessScene("b", List.of(
                        new TriggerBinding("button.pwr.short_press", TriggerSource.PHYSICAL, null,
                                List.of(ResponseStep.of(V2Names.ACTION_PLATFORM_REPORT)))))));

        BusinessConfig prepared = service.prepare(DEVICE, twoScenes).config();

        String tokenA = String.valueOf(prepared.findScene("a").bindings().get(0)
                .responses().get(0).params().get("token"));
        String tokenB = String.valueOf(prepared.findScene("b").bindings().get(0)
                .responses().get(0).params().get("token"));
        assertFalse(tokenA.equals(tokenB), "两个绑定必须能区分，否则上报无法定位到具体规则组");
    }

    // ── 下发 ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("下发使用 business.scenes.replace，body 只有 scenes 且不含 deviceId")
    void applySendsScenesReplaceWithoutDeviceId() {
        service.apply(DEVICE, draft());

        Object body = captureReplaceBody();
        Map<?, ?> map = (Map<?, ?>) body;
        assertEquals(java.util.Set.of("scenes"), map.keySet());
        List<?> scenes = (List<?>) map.get("scenes");
        Map<?, ?> scene = (Map<?, ?>) scenes.get(0);
        assertEquals("dashboard", scene.get("id"));
    }

    @Test
    @DisplayName("下发成功后提交本地状态，并撤销本设备旧 token")
    void applyCommitsStateAndRetainsIssuedTokens() {
        service.apply(DEVICE, draft());

        assertTrue(service.hasActiveBusiness(DEVICE));
        assertEquals(2, tokens.tokenCountOfDevice(DEVICE));
        assertEquals(1, service.activeDeviceCount());
    }

    @Test
    @DisplayName("下发失败不改变本地状态，且撤销本次签发的 token")
    void applyFailureKeepsLocalStateUntouched() {
        when(requests.send(eq(DEVICE), eq(V2Names.BUSINESS_SCENES_REPLACE), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        PlatformRequestService.Outcome.failure(ProtocolErrors.CONFIG_INVALID)));

        PlatformRequestService.Outcome outcome = service.apply(DEVICE, draft()).join();

        assertFalse(outcome.ok());
        assertFalse(service.hasActiveBusiness(DEVICE));
        assertEquals(0, tokens.tokenCountOfDevice(DEVICE), "失败后不得留下未使用的 token");
    }

    @Test
    @DisplayName("能力未就绪时不下发")
    void applyRejectedWhenNotReady() {
        when(capabilities.schemaFor(DEVICE)).thenReturn(Optional.empty());
        when(capabilities.businessAllowed(DEVICE)).thenReturn(false);
        org.mockito.Mockito.doThrow(new com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException(
                        ProtocolErrors.NOT_READY, "not ready"))
                .when(capabilities).requireBusinessAllowed(DEVICE);

        PlatformRequestService.Outcome outcome = service.apply(DEVICE, draft()).join();

        assertFalse(outcome.ok());
        assertFalse(service.hasActiveBusiness(DEVICE));
    }

    @Test
    @DisplayName("校验失败整体拒绝，不下发")
    void applyRejectedWhenConfigInvalid() {
        BusinessConfig invalid = new BusinessConfig(DEVICE, 0L, List.of(
                new BusinessScene("dashboard", List.of(
                        new TriggerBinding("button.pwr.short_press", TriggerSource.PHYSICAL, null,
                                List.of(ResponseStep.of("display.section.show")))))));

        PlatformRequestService.Outcome outcome = service.apply(DEVICE, invalid).join();

        assertFalse(outcome.ok());
        assertFalse(service.hasActiveBusiness(DEVICE));
        assertEquals(0, tokens.tokenCountOfDevice(DEVICE));
    }

    @Test
    @DisplayName("接管后按保存的完整配置重发，用的是同一份 scenes")
    void resendAfterTakeoverUsesSameScenes() {
        service.apply(DEVICE, draft());
        service.resendIfActive(DEVICE);

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(requests, org.mockito.Mockito.times(2))
                .send(eq(DEVICE), eq(V2Names.BUSINESS_SCENES_REPLACE), captor.capture());
        assertEquals(captor.getAllValues().get(0).toString(), captor.getAllValues().get(1).toString());
    }

    @Test
    @DisplayName("能力未同步时暂缓重发")
    void resendSkippedWhenCapabilityNotSynced() {
        service.apply(DEVICE, draft());
        when(capabilities.businessAllowed(DEVICE)).thenReturn(false);

        service.resendIfActive(DEVICE);

        verify(requests, org.mockito.Mockito.times(1))
                .send(eq(DEVICE), eq(V2Names.BUSINESS_SCENES_REPLACE), any());
    }

    // ── 干跑校验 ────────────────────────────────────────────────────────────

    @Test
    @DisplayName("干跑校验不留 token 副作用")
    void validateIsSideEffectFree() {
        BusinessConfigValidator.ValidationResult result = service.validate(DEVICE, draft());

        assertTrue(result.ok(), result.errorSummary());
        assertEquals(0, tokens.triggerTokenCount(), "干跑签发的 token 必须全部撤销");
        assertEquals(0, tokens.reportTokenCount());
    }

    // ── token 与触发 ────────────────────────────────────────────────────────

    @Test
    @DisplayName("sceneIdOfToken 能把上报 token 定位回所属规则组")
    void sceneIdOfTokenResolvesOwningScene() {
        service.apply(DEVICE, draft());
        BusinessConfig config = service.activeState(DEVICE).orElseThrow().config();

        TriggerBinding platformBinding = config.findBindingByToken(
                config.findScene("dashboard").bindings().get(1).token());

        assertEquals("dashboard", config.sceneIdOfToken(platformBinding.token()));
    }

    @Test
    @DisplayName("按平台签发的 token 触发；未登记 token 被拒绝")
    void triggerUsesPlatformIssuedTokenOnly() {
        service.apply(DEVICE, draft());
        String token = service.activeState(DEVICE).orElseThrow().config()
                .findScene("dashboard").bindings().get(1).token();

        assertTrue(service.trigger(DEVICE, token).join().ok());
        assertFalse(service.trigger(DEVICE, "pt_unknown").join().ok());
        assertEquals(ProtocolErrors.BINDING_NOT_FOUND,
                service.trigger(DEVICE, "pt_unknown").join().error());
    }

    @Test
    @DisplayName("无活动业务时触发被拒绝")
    void triggerRejectedWithoutActiveBusiness() {
        assertEquals(ProtocolErrors.BUSINESS_NOT_ACTIVE, service.trigger(DEVICE, "pt_x").join().error());
    }

    @Test
    @DisplayName("上报只受理平台签发的 token，且设备必须匹配")
    void interactionReportRequiresPlatformIssuedToken() {
        service.apply(DEVICE, draft());
        String reportToken = String.valueOf(service.activeState(DEVICE).orElseThrow().config()
                .findScene("dashboard").bindings().get(0).responses().get(1).params().get("token"));

        assertTrue(service.handleInteractionReport(DEVICE, reportToken));
        assertFalse(service.handleInteractionReport(DEVICE, "rt_forged"), "终端自造 token 必须丢弃");
        assertFalse(service.handleInteractionReport("dev-other", reportToken), "跨设备 token 必须丢弃");
    }

    // ── 清理 ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("清理后不再有活动业务，token 全部撤销")
    void resetClearsBusiness() {
        service.apply(DEVICE, draft());

        assertTrue(service.reset(DEVICE).join().ok());

        assertFalse(service.hasActiveBusiness(DEVICE));
        assertEquals(0, tokens.tokenCountOfDevice(DEVICE));
        verify(publisher).publishEvent(any(BusinessClearedEvent.class));
    }

    // ── 重启恢复（R25 / M1.3） ───────────────────────────────────────────────

    /**
     * 造一个"平台重启后"的服务实例：内存缓存全新，但 token 存放处与配置来源沿用。
     *
     * <p>这正是真实重启的形状——token 与部署记录在库里，内存里什么都没有。用同一个内存实现来
     * 代替"同一张表"，是为了让"跨实例可见"这件事成为测试里的显式前提，而不是靠巧合。</p>
     */
    private BusinessConfigService restarted() {
        return new BusinessConfigService(capabilities, new BusinessConfigValidator(properties),
                tokens, requests, properties, publisher, restoredConfigs);
    }

    @Test
    @DisplayName("平台重启后从部署记录恢复：重连即重发配置，且冻结的 token 仍能触发")
    void restoresActiveBusinessAfterRestart() {
        service.apply(DEVICE, draft());
        BusinessConfig frozen = service.activeState(DEVICE).orElseThrow().config();
        String frozenToken = frozen.findScene("dashboard").bindings().get(1).token();
        assertNotNull(frozenToken, "冻结配置里应当带着部署时签发的 token");

        // 部署记录里固化的就是这一份；重启后内存为空
        restoredConfigs.put(DEVICE, frozen);
        BusinessConfigService afterRestart = restarted();
        assertFalse(afterRestart.hasActiveBusiness(DEVICE), "重启后内存里本就没有活动业务");

        // 设备重连 → device.ready → 平台应当把配置推回去
        afterRestart.resendIfActive(DEVICE);
        ArgumentCaptor<Object> resentBodies = ArgumentCaptor.forClass(Object.class);
        verify(requests, times(2))
                .send(eq(DEVICE), eq(V2Names.BUSINESS_SCENES_REPLACE), resentBodies.capture());
        assertEquals(frozen.toWireBody(), resentBodies.getAllValues().get(1),
                "重发内容必须与部署时冻结的那份逐字一致（含 token）");

        // 恢复的是"当时那一份"，token 不变；否则设备手里的 token 会与平台对不上
        BusinessConfig resent = afterRestart.activeState(DEVICE).orElseThrow().config();
        assertEquals(frozenToken, resent.findScene("dashboard").bindings().get(1).token(),
                "重发不得重新签发 token");
        assertEquals(frozen.configVersion(), resent.configVersion());
    }

    @Test
    @DisplayName("恢复后的配置可被触发：token 既能解析，也能找到对应绑定")
    void restoredConfigIsTriggerable() {
        service.apply(DEVICE, draft());
        BusinessConfig frozen = service.activeState(DEVICE).orElseThrow().config();
        String frozenToken = frozen.findScene("dashboard").bindings().get(1).token();
        restoredConfigs.put(DEVICE, frozen);

        assertTrue(restarted().trigger(DEVICE, frozenToken).join().ok(),
                "重启后冻结的 token 必须仍可触发——这正是 token 落库的意义");
    }

    @Test
    @DisplayName("重启后在重连重发之前收到合法上报时先恢复部署状态")
    void interactionReportRestoresBeforeResend() {
        service.apply(DEVICE, draft());
        BusinessConfig applied = service.activeState(DEVICE).orElseThrow().config();
        String reportToken = String.valueOf(applied.findScene("dashboard")
                .bindings().get(0).responses().get(1).params().get("token"));
        restoredConfigs.put(DEVICE, applied);

        BusinessConfigService afterRestart = restarted();

        assertTrue(afterRestart.handleInteractionReport(DEVICE, reportToken));
        assertTrue(afterRestart.hasActiveBusiness(DEVICE));
    }

    @Test
    @DisplayName("内存命中时不回落持久化来源：恢复路径不该出现在每次触发上")
    void restoreIsNotConsultedWhenCacheHits() {
        service.apply(DEVICE, draft());
        int before = restoredConfigs.queries();

        service.resendIfActive(DEVICE);

        assertEquals(before, restoredConfigs.queries(), "有活动状态时不得查询持久化来源");
    }

    @Test
    @DisplayName("没有可恢复的部署时如实返回无活动业务，不伪造状态")
    void withoutPersistedDeploymentNothingIsRestored() {
        assertEquals(ProtocolErrors.BUSINESS_NOT_ACTIVE,
                restarted().trigger(DEVICE, "pt_x").join().error());
    }

    @Test
    @DisplayName("固化的配置为空时不恢复：空配置不得伪装成有活动业务")
    void emptyPersistedConfigIsNotRestored() {
        restoredConfigs.put(DEVICE, BusinessConfig.empty(DEVICE, 7L));

        BusinessConfigService afterRestart = restarted();
        afterRestart.resendIfActive(DEVICE);

        assertFalse(afterRestart.hasActiveBusiness(DEVICE));
        assertEquals(ProtocolErrors.BUSINESS_NOT_ACTIVE,
                afterRestart.trigger(DEVICE, "pt_x").join().error());
    }
}
