package com.zwbd.agentnexus.sdui.v2.transport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.V2TestSupport;
import com.zwbd.agentnexus.sdui.orchestration.contract.DeviceDeploymentRecovery;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.InMemoryCapabilitySnapshotStore;
import com.zwbd.agentnexus.sdui.v2.capability.InMemoryDeviceCapabilityLinkStore;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaKind;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaStreamAssembler;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.display.V2SystemViews;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import com.zwbd.agentnexus.sdui.v2.session.DevicePresenceService;
import com.zwbd.agentnexus.sdui.v2.sim.SimulatedLcd085Device;
import com.zwbd.agentnexus.sdui.v2.system.SystemCommandService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * 初始化与 Schema 协商的顺序。
 *
 * <p>这是全链路最容易出错的一段：平台与终端互等，任何一步的判定放宽都会表现为"连上了但没反应"。
 * 因此用例围绕**边界时刻**组织 —— 什么时候允许下发业务，什么时候绝对不允许。</p>
 */
class V2SessionBootstrapServiceTest {

    private static final String DEVICE = "dev-1";
    private static final String WARMUP = "warmup-device";

    private final ObjectMapper objectMapper = new ObjectMapper();

    private CapabilityRegistryV2 capabilities;
    private DeviceDeploymentRecovery deploymentRecovery;
    private SystemCommandService systemCommandService;
    private PlatformRequestService requests;
    private DevicePresenceService presence;
    private DeviceTaskExecutor deviceTasks;
    private DeviceTenantScope tenantScope;
    private PrimaryViewPublisher primaryViews;
    private SchemaStreamAssembler assembler;
    private V2SessionBootstrapService bootstrap;
    private Runnable readyInitialization;

    @BeforeEach
    void setUp() {
        capabilities = new CapabilityRegistryV2(new InMemoryCapabilitySnapshotStore(),
                new InMemoryDeviceCapabilityLinkStore());
        deploymentRecovery = mock(DeviceDeploymentRecovery.class);
        systemCommandService = mock(SystemCommandService.class);
        requests = mock(PlatformRequestService.class);
        presence = mock(DevicePresenceService.class);
        deviceTasks = mock(DeviceTaskExecutor.class);
        tenantScope = mock(DeviceTenantScope.class);
        primaryViews = mock(PrimaryViewPublisher.class);
        readyInitialization = null;
        // 设备跑道按执行顺序同步跑：device.ready 的初始化留到用例显式触发，
        // Schema 窗口推进则立即执行，模拟真实的"结果到达后继续要下一窗"。
        when(deviceTasks.execute(anyString(), anyString(), any())).thenAnswer(invocation -> {
            Runnable action = invocation.getArgument(2);
            if ("device.ready".equals(invocation.getArgument(1))) {
                readyInitialization = action;
            } else {
                action.run();
            }
            return true;
        });
        org.mockito.Mockito.doAnswer(invocation -> {
            ((Runnable) invocation.getArgument(1)).run();
            return null;
        }).when(tenantScope).runWith(eq(DEVICE), any());
        when(requests.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));

        assembler = new SchemaStreamAssembler(objectMapper);
        bootstrap = new V2SessionBootstrapService(capabilities, assembler,
                deploymentRecovery, systemCommandService, requests, presence, deviceTasks, tenantScope,
                primaryViews);
    }

    /** 模拟终端：首窗声明整份 Schema，每个窗口只发请求的那几片（700 字节一片）。 */
    private void feedWindow(SchemaKind kind, int from, int count) {
        String json = kind == SchemaKind.COMMAND
                ? SimulatedLcd085Device.COMMAND_SCHEMA_JSON
                : SimulatedLcd085Device.UI_SCHEMA_JSON;
        byte[] raw = json.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        int chunkBytes = 700;
        int total = (raw.length + chunkBytes - 1) / chunkBytes;
        if (from == 0) {
            assembler.begin(DEVICE, kind, com.zwbd.agentnexus.sdui.v2.capability.CapabilityHash.sha256Hex(raw),
                    raw.length, total);
        }
        int end = Math.min(from + count, total);
        for (int index = from; index < end; index++) {
            int start = index * chunkBytes;
            int stop = Math.min(start + chunkBytes, raw.length);
            byte[] payload = new byte[3 + stop - start];
            payload[0] = (byte) kind.binaryKind();
            payload[1] = (byte) (index >>> 8);
            payload[2] = (byte) index;
            System.arraycopy(raw, start, payload, 3, stop - start);
            assembler.append(DEVICE, payload);
        }
    }

    // ── 接管 ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("连接接管只清协商上下文，不在此刻恢复业务")
    void takeoverResetsNegotiationOnly() {
        bootstrap.onHello(DEVICE, "lcd085.v2",
                SimulatedLcd085Device.COMMAND_SCHEMA_HASH, SimulatedLcd085Device.UI_SCHEMA_HASH);
        capabilities.markReady(DEVICE);

        bootstrap.onConnectionTakenOver(new DeviceConnectionTakenOverEvent(DEVICE, 1L, 2L));

        assertEquals(CapabilityRegistryV2.Readiness.HELLO_PENDING, capabilities.readinessOf(DEVICE));
        // 新连接必须重新走完整 handshake，业务恢复只在 device.ready 之后
        verify(deploymentRecovery, never()).recover(anyString());
    }

    // ── 请求缺失的 Schema ───────────────────────────────────────────────────

    @Test
    @DisplayName("hash 未知：请求 command Schema，且不下发 schemas.ready")
    void requestsMissingSchema() {
        bootstrap.onHello(DEVICE, "lcd085.v2", "unknown-command-hash", "unknown-ui-hash");

        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(requests).send(eq(DEVICE), eq(V2Names.DEVICE_SCHEMA_GET), body.capture());
        assertEquals("command", ((Map<?, ?>) body.getValue()).get("kind"), "先取 command");
        verify(requests, never()).send(anyString(), eq(V2Names.DEVICE_SCHEMAS_READY), any());
        assertFalse(capabilities.businessAllowed(DEVICE));
    }

    @Test
    @DisplayName("缓存命中：不再请求，直接下发 schemas.ready，但仍未放行业务")
    void usesCacheAndSendsSchemasReady() {
        warmCache();

        bootstrap.onHello(DEVICE, "lcd085.v2",
                SimulatedLcd085Device.COMMAND_SCHEMA_HASH, SimulatedLcd085Device.UI_SCHEMA_HASH);

        verify(requests, never()).send(anyString(), eq(V2Names.DEVICE_SCHEMA_GET), any());
        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(requests).send(eq(DEVICE), eq(V2Names.DEVICE_SCHEMAS_READY), body.capture());

        Map<?, ?> ready = (Map<?, ?>) body.getValue();
        assertEquals(SimulatedLcd085Device.COMMAND_SCHEMA_HASH, ready.get("command_hash"));
        assertEquals(SimulatedLcd085Device.UI_SCHEMA_HASH, ready.get("ui_hash"));

        assertEquals(CapabilityRegistryV2.Readiness.READY_SENT, capabilities.readinessOf(DEVICE));
        assertFalse(capabilities.businessAllowed(DEVICE), "平台发出 ready ≠ 终端确认");
        verify(deploymentRecovery, never()).recover(anyString());
    }

    @Test
    @DisplayName("按窗口拉取：终端只出请求的那几片，收齐两份后下发 schemas.ready")
    void pullsSchemaByWindowsThenSendsReady() {
        when(requests.send(eq(DEVICE), eq(V2Names.DEVICE_SCHEMA_GET), any())).thenAnswer(invocation -> {
            Map<?, ?> body = (Map<?, ?>) invocation.getArgument(2);
            int from = ((Number) body.get("from")).intValue();
            int count = ((Number) body.get("count")).intValue();
            SchemaKind kind = SchemaKind.fromWire(String.valueOf(body.get("kind"))).orElseThrow();
            feedWindow(kind, from, count);
            return CompletableFuture.completedFuture(PlatformRequestService.Outcome.success());
        });

        bootstrap.onHello(DEVICE, "lcd085.v3",
                SimulatedLcd085Device.COMMAND_SCHEMA_HASH, SimulatedLcd085Device.UI_SCHEMA_HASH);

        verify(requests).send(eq(DEVICE), eq(V2Names.DEVICE_SCHEMAS_READY), any());
        assertEquals(CapabilityRegistryV2.Readiness.READY_SENT, capabilities.readinessOf(DEVICE));
        assertFalse(capabilities.businessAllowed(DEVICE), "平台发出 ready ≠ 终端确认");

        // 每一窗都不超过声明的窗口大小，且终端从不一次性收下整份 Schema
        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(requests, org.mockito.Mockito.atLeast(2))
                .send(eq(DEVICE), eq(V2Names.DEVICE_SCHEMA_GET), body.capture());
        for (Object sent : body.getAllValues()) {
            assertEquals(2, ((Number) ((Map<?, ?>) sent).get("count")).intValue());
        }
    }

    @Test
    @DisplayName("重复推进不产生第二次 schemas.ready")
    void readyIsSentOnce() {
        warmCache();
        bootstrap.onHello(DEVICE, "lcd085.v2",
                SimulatedLcd085Device.COMMAND_SCHEMA_HASH, SimulatedLcd085Device.UI_SCHEMA_HASH);

        bootstrap.onSchemaReceived(DEVICE, SchemaKind.COMMAND);
        bootstrap.onSchemaReceived(DEVICE, SchemaKind.UI);

        verify(requests, times(1)).send(eq(DEVICE), eq(V2Names.DEVICE_SCHEMAS_READY), any());
    }

    @Test
    @DisplayName("未认领设备 ready 后展示认领码，不恢复已部署业务")
    void unclaimedDeviceGetsClaimScreenInsteadOfBusinessRestore() {
        warmCache();
        bootstrap.onHello(DEVICE, "lcd085.v2",
                SimulatedLcd085Device.COMMAND_SCHEMA_HASH, SimulatedLcd085Device.UI_SCHEMA_HASH);
        when(presence.showClaimCodeIfUnclaimed(DEVICE)).thenReturn(true);

        bootstrap.onDeviceReady(DEVICE);

        assertTrue(capabilities.businessAllowed(DEVICE));
        verify(presence, never()).showClaimCodeIfUnclaimed(DEVICE);
        runReadyInitialization();
        verify(presence).showClaimCodeIfUnclaimed(DEVICE);
        verify(deploymentRecovery, never()).recover(anyString());
        verify(systemCommandService, never()).resendDesired(anyString());
    }

    // ── 业务可用边界 ────────────────────────────────────────────────────────

    @Test
    @DisplayName("device.ready 之后才恢复业务配置与系统期望值")
    void businessResumedOnlyAfterDeviceReady() {
        when(deploymentRecovery.recover(DEVICE))
                .thenReturn(true);
        warmCache();
        bootstrap.onHello(DEVICE, "lcd085.v2",
                SimulatedLcd085Device.COMMAND_SCHEMA_HASH, SimulatedLcd085Device.UI_SCHEMA_HASH);

        bootstrap.onDeviceReady(DEVICE);

        assertEquals(CapabilityRegistryV2.Readiness.READY, capabilities.readinessOf(DEVICE));
        verify(deploymentRecovery, never()).recover(anyString());
        runReadyInitialization();
        verify(deploymentRecovery).recover(DEVICE);
        verifyNoInteractions(primaryViews);
        verify(systemCommandService).resendDesired(DEVICE);
    }

    @Test
    @DisplayName("重复 device.ready 不重复排队业务初始化")
    void duplicateDeviceReadyIsIgnored() {
        warmCache();
        bootstrap.onHello(DEVICE, "lcd085.v2",
                SimulatedLcd085Device.COMMAND_SCHEMA_HASH, SimulatedLcd085Device.UI_SCHEMA_HASH);

        bootstrap.onDeviceReady(DEVICE);
        bootstrap.onDeviceReady(DEVICE);

        verify(deviceTasks, times(1)).execute(eq(DEVICE), eq("device.ready"), any());
    }

    @Test
    @DisplayName("已认领设备 ready 后若无生效业务则显示平台默认页")
    void claimedDeviceWithoutBusinessGetsDefaultPage() {
        warmCache();
        bootstrap.onHello(DEVICE, "lcd085.v2",
                SimulatedLcd085Device.COMMAND_SCHEMA_HASH, SimulatedLcd085Device.UI_SCHEMA_HASH);
        when(presence.showClaimCodeIfUnclaimed(DEVICE)).thenReturn(false);
        when(deploymentRecovery.recover(DEVICE)).thenReturn(false);

        bootstrap.onDeviceReady(DEVICE);
        runReadyInitialization();

        verify(primaryViews).publishSection(DEVICE, V2SystemViews.deviceDefault(), null);
        verify(deploymentRecovery).recover(DEVICE);
        verify(systemCommandService).resendDesired(DEVICE);
    }

    @Test
    @DisplayName("device.ready 初始化排队失败时关闭设备业务准入")
    void initializationQueueRejectionFailsReadinessClosed() {
        warmCache();
        bootstrap.onHello(DEVICE, "lcd085.v2",
                SimulatedLcd085Device.COMMAND_SCHEMA_HASH, SimulatedLcd085Device.UI_SCHEMA_HASH);
        when(deviceTasks.execute(eq(DEVICE), eq("device.ready"), any())).thenReturn(false);

        bootstrap.onDeviceReady(DEVICE);

        assertEquals(CapabilityRegistryV2.Readiness.FAILED, capabilities.readinessOf(DEVICE));
        verify(presence, never()).showClaimCodeIfUnclaimed(anyString());
    }

    @Test
    @DisplayName("Schema 未就位时的 device.ready 不放行业务")
    void prematureDeviceReadyDoesNotResumeBusiness() {
        bootstrap.onHello(DEVICE, "lcd085.v2", "unknown-command-hash", "unknown-ui-hash");

        bootstrap.onDeviceReady(DEVICE);

        assertEquals(CapabilityRegistryV2.Readiness.FAILED, capabilities.readinessOf(DEVICE));
        verify(presence, never()).showClaimCodeIfUnclaimed(anyString());
        verify(deploymentRecovery, never()).recover(anyString());
        verify(systemCommandService, never()).resendDesired(anyString());
    }

    @Test
    @DisplayName("schemas.ready 下发失败时标记协商失败，不放行业务")
    void readyFailureBlocksBusiness() {
        when(requests.send(eq(DEVICE), eq(V2Names.DEVICE_SCHEMAS_READY), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        PlatformRequestService.Outcome.failure("invalid_request")));
        warmCache();

        bootstrap.onHello(DEVICE, "lcd085.v2",
                SimulatedLcd085Device.COMMAND_SCHEMA_HASH, SimulatedLcd085Device.UI_SCHEMA_HASH);

        assertEquals(CapabilityRegistryV2.Readiness.FAILED, capabilities.readinessOf(DEVICE));
        assertFalse(capabilities.businessAllowed(DEVICE));
    }

    @Test
    @DisplayName("device.schema.get 失败时标记协商失败，不放行业务")
    void schemaGetFailureBlocksBusiness() {
        when(requests.send(eq(DEVICE), eq(V2Names.DEVICE_SCHEMA_GET), any()))
                .thenReturn(CompletableFuture.completedFuture(
                        PlatformRequestService.Outcome.failure("unsupported_request")));

        bootstrap.onHello(DEVICE, "lcd085.v2", "unknown-command-hash", "unknown-ui-hash");

        assertEquals(CapabilityRegistryV2.Readiness.FAILED, capabilities.readinessOf(DEVICE));
    }

    // ── 辅助 ────────────────────────────────────────────────────────────────

    /** 先用另一台设备把两份 Schema 灌进全局缓存，使后续设备能走缓存命中路径。 */
    private void warmCache() {
        V2TestSupport.bootstrapCapability(capabilities, WARMUP);
        assertTrue(capabilities.isKnown(SchemaKind.COMMAND, SimulatedLcd085Device.COMMAND_SCHEMA_HASH));
        assertTrue(capabilities.isKnown(SchemaKind.UI, SimulatedLcd085Device.UI_SCHEMA_HASH));
    }

    private void runReadyInitialization() {
        assertTrue(readyInitialization != null, "ready side effects should be queued");
        readyInitialization.run();
    }
}
