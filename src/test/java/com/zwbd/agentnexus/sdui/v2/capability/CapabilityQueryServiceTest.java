package com.zwbd.agentnexus.sdui.v2.capability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.model.SduiDevice;
import com.zwbd.agentnexus.sdui.repo.SduiDeviceRepository;
import com.zwbd.agentnexus.sdui.v2.V2TestSupport;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.sim.SimulatedLcd085Device;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 能力查询的唯一出口。
 *
 * <p>重点固定三件事：租户边界在服务内完成（{@code sdui_device} 是全局表）、在线态只认 v2 连接注册表、
 * 板型是设备聚合而不是独立数据源。</p>
 */
class CapabilityQueryServiceTest {

    private static final String USER = "alice";

    private CapabilityRegistryV2 registry;
    private DeviceConnectionRegistry connections;
    private SduiDeviceRepository devices;
    private CapabilityQueryService service;

    @BeforeEach
    void setUp() {
        GlobalContext.set(GlobalContext.KEY_USER_ID, USER);
        registry = new CapabilityRegistryV2(new InMemoryCapabilitySnapshotStore());
        connections = mock(DeviceConnectionRegistry.class);
        devices = mock(SduiDeviceRepository.class);
        service = new CapabilityQueryService(registry, connections, devices);
    }

    @AfterEach
    void tearDown() {
        GlobalContext.clear();
    }

    @Test
    @DisplayName("摘要暴露协商进度、两份 Schema hash 与能力规模")
    void summaryExposesSyncState() {
        syncDevice("dev-a");

        Map<String, Object> summary = service.summary("dev-a");

        assertEquals("READY", summary.get("syncState"), "只有 device.ready 之后才是 READY");
        assertEquals(true, summary.get("schemaSynced"));
        assertEquals(SimulatedLcd085Device.SCHEMA.actions().size(), summary.get("actionCount"));
        assertEquals(SimulatedLcd085Device.SCHEMA.triggers().size(), summary.get("triggerCount"));
        assertEquals(SimulatedLcd085Device.COMMAND_SCHEMA_HASH, summary.get("commandSchemaHash"));
        assertEquals(SimulatedLcd085Device.UI_SCHEMA_HASH, summary.get("uiSchemaHash"));

        @SuppressWarnings("unchecked")
        Map<String, Object> surface = (Map<String, Object>) summary.get("surface");
        assertNotNull(surface.get("screen"));
        assertNotNull(surface.get("ui"));
    }

    @Test
    @DisplayName("板型目前不可知：终端 Schema 不声明机型，设备表也没有板型列")
    void boardIsUnavailableUntilTerminalDeclaresIt() {
        syncDevice("dev-a");

        // 这是已登记的缺口，不是实现遗漏：能力 Schema 描述"能做什么"，不描述"是什么机型"。
        // 断言成"返回空"是为了让缺口保持可见——若哪天它悄悄有值了，这条用例会提醒回来更新契约。
        assertTrue(service.boardOf("dev-a").isEmpty());
        assertNull(service.summary("dev-a").get("board"));
    }

    @Test
    @DisplayName("未同步设备的摘要不谎报能力")
    void unsyncedDeviceHasNoCapabilities() {
        Map<String, Object> summary = service.summary("dev-x");

        assertEquals("HELLO_PENDING", summary.get("syncState"));
        assertEquals(false, summary.get("schemaSynced"));
        assertNull(summary.get("board"));
        assertEquals(0, summary.get("actionCount"));
        assertNull(summary.get("surface"));
        assertTrue(service.actions("dev-x").isEmpty());
        assertTrue(service.triggers("dev-x").isEmpty());
        assertTrue(service.sectionTypes("dev-x").isEmpty());
    }

    @Test
    @DisplayName("动作目录按 usableIn 区分可达性")
    void actionsExposeUsableIn() {
        syncDevice("dev-a");

        List<Map<String, Object>> actions = service.actions("dev-a");

        Map<String, Object> rgb = find(actions, "feedback.rgb.set");
        assertEquals(false, rgb.get("usableInRequest"));
        assertEquals(true, rgb.get("usableInBinding"));

        Map<String, Object> reboot = find(actions, "system.reboot");
        assertEquals(true, reboot.get("usableInRequest"));
        assertEquals(false, reboot.get("usableInBinding"));

        // 终端 Schema 只声明动作名清单，不声明参数取值域；投影不编造参数约束，
        // 参数级校验属于平台能力契约（M7）。
        assertTrue(service.actions("dev-a").stream()
                .allMatch(action -> ((List<?>) action.get("params")).isEmpty()));
    }

    @Test
    @DisplayName("触发源目录暴露可配置标记与上限")
    void triggersExposeConfigurable() {
        syncDevice("dev-a");

        Map<String, Object> platform = find(service.triggers("dev-a"), "platform.trigger");

        assertEquals("platform", platform.get("source"));
        assertEquals(true, platform.get("configurable"));
        assertEquals(4, platform.get("maxResponses"));
    }

    @Test
    @DisplayName("同步进度给出业务准入判定")
    void syncReportsBusinessAllowed() {
        syncDevice("dev-a");

        Map<String, Object> sync = service.sync("dev-a");

        assertEquals("READY", sync.get("state"));
        assertEquals(true, sync.get("businessAllowed"));
    }

    @Test
    @DisplayName("设备按板型聚合；板型不可知时归入未归类桶而不是被丢弃")
    void boardsAggregateDevices() {
        syncDevice("dev-a");
        SduiDevice unsynced = device("dev-b");
        when(devices.findByOwnerUserId(USER)).thenReturn(List.of(device("dev-a"), unsynced));
        when(connections.isOnline("dev-a")).thenReturn(true);

        List<Map<String, Object>> boards = service.boards();

        // 两台设备都进"未归类"：一台是没有板型信息，另一台还没同步。
        Map<String, Object> unclassified = boards.stream()
                .filter(b -> b.get("board") == null)
                .findFirst().orElseThrow();
        assertEquals(2, unclassified.get("deviceCount"));
        assertEquals(1, unclassified.get("onlineCount"));
        assertNotNull(unclassified.get("label"));
    }

    @Test
    @DisplayName("代表设备优先取在线的那台")
    void representativeDevicePrefersOnline() {
        syncDevice("dev-a");
        syncDevice("dev-b");
        when(devices.findByOwnerUserId(USER)).thenReturn(List.of(device("dev-a"), device("dev-b")));
        when(connections.isOnline("dev-b")).thenReturn(true);

        // 板型不可知，因此按"未归类"这个桶来选代表设备（board 传 null 表示不限板型）
        assertEquals(Optional.of("dev-b"), service.representativeDevice(null));
    }

    @Test
    @DisplayName("租户边界在服务内完成")
    void tenantBoundaryIsEnforced() {
        when(devices.findById("dev-a")).thenReturn(Optional.of(device("dev-a", "bob")));

        assertTrue(service.device("dev-a").isEmpty(), "不能读到别的租户的设备");
        assertTrue(service.representativeDevice(null).isEmpty());
    }

    @Test
    @DisplayName("概览统计已同步设备数")
    void overviewCountsSyncedDevices() {
        syncDevice("dev-a");
        when(devices.findByOwnerUserId(USER)).thenReturn(List.of(device("dev-a"), device("dev-b")));

        Map<String, Object> overview = service.overview();

        assertEquals(2, overview.get("deviceCount"));
        assertEquals(1L, overview.get("syncedCount"));
    }

    @Test
    @DisplayName("Section 类型门禁读设备声明的 surface.ui，不并读旧能力快照")
    void sectionTypesComeFromSchema() {
        syncDevice("dev-a");

        Set<String> supported = service.sectionTypes("dev-a");

        assertEquals(new LinkedHashSet<>(SimulatedLcd085Device.SCHEMA.surface().ui().sectionTypes()), supported);
        assertTrue(supported.contains("text_section"));
        assertFalse(supported.contains("map_section"), "设备没声明的类型不能凭空出现");
    }

    // ── 辅助 ───────────────────────────────────────────────────────────────

    /**
     * 让设备完成一次真实的能力协商（hello → 两份 Schema → ready）。
     *
     * <p>走真实路径而不是直接塞缓存：{@code schemaFor} 的可用性判定读的是协商进度，
     * 绕过它会让"未 ready 却查得到能力"这类问题测不出来。</p>
     */
    private void syncDevice(String deviceId) {
        V2TestSupport.bootstrapCapability(registry, deviceId);
    }

    private static SduiDevice device(String deviceId) {
        return device(deviceId, USER);
    }

    private static SduiDevice device(String deviceId, String owner) {
        SduiDevice device = new SduiDevice();
        device.setDeviceId(deviceId);
        device.setName(deviceId);
        device.setOwnerUserId(owner);
        return device;
    }

    private static Map<String, Object> find(List<Map<String, Object>> items, String name) {
        return items.stream()
                .filter(item -> name.equals(item.get("name")) || name.equals(item.get("id")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("未找到条目: " + name));
    }
}
