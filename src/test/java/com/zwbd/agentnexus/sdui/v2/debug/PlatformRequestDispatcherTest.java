package com.zwbd.agentnexus.sdui.v2.debug;

import com.zwbd.agentnexus.sdui.v2.audio.AudioCommandService;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.display.DisplayCommandService;
import com.zwbd.agentnexus.sdui.v2.display.DisplaySessionService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolErrors;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.sim.SimulatedLcd085Device;
import com.zwbd.agentnexus.sdui.v2.system.SystemCommandService;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;

/**
 * 调试域下行出口。
 *
 * <p>固定两条约定：调试与业务同路（都走 {@code PlatformRequestService} 与同一套状态化服务），
 * 以及可达性由设备 Schema 的 {@code usableIn} 决定——平台发不出请求的动作必须如实返回，不能伪造下行。
 */
class PlatformRequestDispatcherTest {

    private static final String DEVICE = "dev-1";

    private PlatformRequestService requests;
    private DisplayCommandService display;
    private PrimaryViewPublisher primaryView;
    private AudioCommandService audio;
    private SystemCommandService system;
    private BusinessConfigService business;
    private CapabilityQueryService capabilities;
    private DisplaySessionService displaySessions;
    private DebugRequestJournal hub;
    private PlatformRequestDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        requests = mock(PlatformRequestService.class);
        display = mock(DisplayCommandService.class);
        primaryView = mock(PrimaryViewPublisher.class);
        audio = mock(AudioCommandService.class);
        system = mock(SystemCommandService.class);
        business = mock(BusinessConfigService.class);
        capabilities = mock(CapabilityQueryService.class);
        displaySessions = mock(DisplaySessionService.class);
        hub = mock(DebugRequestJournal.class);

        when(capabilities.online(DEVICE)).thenReturn(true);
        when(capabilities.schemaOf(DEVICE)).thenReturn(Optional.of(SimulatedLcd085Device.SCHEMA));
        when(requests.send(anyString(), anyString(), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        when(system.setVolume(anyString(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        when(system.setBrightness(anyString(), anyInt()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));

        dispatcher = new PlatformRequestDispatcher(requests, display, primaryView, audio, system, business,
                capabilities, mock(com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2.class), displaySessions, hub);
    }

    @Test
    @DisplayName("系统命令路由到系统服务，而不是通用下发")
    void routesSystemRequest() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("value", 40);

        PlatformRequestDispatcher.Result result = dispatcher.dispatch(DEVICE, V2Names.SYSTEM_VOLUME_SET, params);

        assertTrue(result.ok());
        assertTrue(result.declared());
        assertTrue(result.reachable());
        verify(system).setVolume(DEVICE, 40);
        verify(requests, never()).send(anyString(), anyString(), any());
    }

    @Test
    void platformDebugResultAndJournalUseOperationIdentity() {
        var definition = new DebugOperationCatalog().require("debug.brightness.set");
        var result = dispatcher.dispatchOperation(DEVICE, definition, Map.of("value", 40));
        assertTrue(result.ok());
        assertEquals("debug.brightness.set", result.name());
        verify(system).setBrightness(DEVICE, 40);
        verify(hub).record(eq(DEVICE), argThat(entry -> entry.name().equals("debug.brightness.set")
                && entry.requestId().equals(result.requestId())));
        verifyNoInteractions(requests, business);
    }

    @Test
    void ordinaryOperationsDoNotPolluteDebugJournal() {
        assertTrue(dispatcher.ordinaryOperation(() ->
                dispatcher.dispatch(DEVICE, V2Names.SYSTEM_VOLUME_SET, Map.of("value", 40))).ok());
        verifyNoInteractions(hub);
    }

    @Test
    @DisplayName("未登记的请求名走通用下发，但如实标注 declared=false")
    void unknownNameFallsBackToGenericSend() {
        PlatformRequestDispatcher.Result result =
                dispatcher.dispatch(DEVICE, "vendor.custom.thing", Map.of());

        assertTrue(result.ok());
        assertFalse(result.declared(), "设备 Schema 未声明该动作，必须如实标注");
        verify(requests).send(eq(DEVICE), eq("vendor.custom.thing"), any());
    }

    @Test
    @DisplayName("v3 本地可执行命令也可由平台直接请求")
    void bindingCapableCommandIsRequestable() {
        PlatformRequestDispatcher.Result result =
                dispatcher.dispatch(DEVICE, "feedback.rgb.set", Map.of("r", 1, "g", 2, "b", 3));

        assertTrue(result.ok());
        assertTrue(result.reachable());
        verify(requests).send(eq(DEVICE), eq("feedback.rgb.set"), any());
        verify(hub).record(eq(DEVICE), any());
    }

    @Test
    @DisplayName("设备离线时不下发")
    void offlineDeviceIsRefused() {
        when(capabilities.online(DEVICE)).thenReturn(false);

        PlatformRequestDispatcher.Result result = dispatcher.dispatch(DEVICE, V2Names.SYSTEM_REBOOT, Map.of());

        assertFalse(result.ok());
        assertEquals(ProtocolErrors.NOT_CONNECTED, result.error());
        verify(system, never()).reboot(anyString());
    }

    @Test
    @DisplayName("请求名为空被拒绝")
    void blankNameIsRefused() {
        PlatformRequestDispatcher.Result result = dispatcher.dispatch(DEVICE, "  ", Map.of());

        assertFalse(result.ok());
        assertEquals(ProtocolErrors.INVALID_VALUE, result.error());
    }

    @Test
    @DisplayName("view 的 section 模式走主视图出口、整段下发并透传 scene_id")
    void publishViewSectionUsesPrimaryViewPublisher() {
        Map<String, Object> section = Map.of("sectionId", "s1", "sectionType", "text_section");
        when(primaryView.deliver(eq(DEVICE), any(), eq("dashboard")))
                .thenReturn(PlatformRequestService.Outcome.success());

        PlatformRequestDispatcher.Result result =
                dispatcher.publishView(DEVICE,
                        new DebugViewRequest("section", section, "dashboard", null, null, null, null));

        assertTrue(result.ok());
        assertEquals(V2Names.DISPLAY_SECTION_SET, result.name());
        // 必须走 PrimaryViewPublisher 而不是直接调 DisplayCommandService：平台侧要记住这块界面上
        // 生效的规则组，否则 scenes.replace 之后的重推会无据可依。
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(primaryView).deliver(eq(DEVICE), captor.capture(), eq("dashboard"));
        verify(display, never()).sendSection(anyString(), any(), anyString());
        assertEquals(section, captor.getValue());
        verify(hub).record(eq(DEVICE), any());
    }

    @Test
    @DisplayName("view 的 section 模式缺少 section 时被拒绝")
    void publishViewSectionWithoutBodyIsRefused() {
        PlatformRequestDispatcher.Result result = dispatcher.publishView(DEVICE,
                new DebugViewRequest("section", null, null, null, null, null, null));

        assertFalse(result.ok());
        assertEquals(ProtocolErrors.INVALID_VALUE, result.error());
        verify(primaryView, never()).deliver(anyString(), any(), anyString());
    }

    @Test
    @DisplayName("未知 view 模式被拒绝")
    void publishViewUnknownModeIsRefused() {
        PlatformRequestDispatcher.Result result = dispatcher.publishView(DEVICE,
                new DebugViewRequest("patch", null, null, null, null, null, null));

        assertFalse(result.ok());
        assertEquals(ProtocolErrors.INVALID_VALUE, result.error());
    }







    @Test
    @DisplayName("记录进请求日志的条目带 requestId 与结果")
    void journalEntryCarriesOutcome() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("value", 10);
        dispatcher.dispatch(DEVICE, V2Names.SYSTEM_BRIGHTNESS_SET, params);

        ArgumentCaptor<DebugJournalEntry> captor = ArgumentCaptor.forClass(DebugJournalEntry.class);
        verify(hub).record(eq(DEVICE), captor.capture());
        DebugJournalEntry entry = captor.getValue();

        assertNotNull(entry.requestId());
        assertEquals(V2Names.SYSTEM_BRIGHTNESS_SET, entry.name());
        assertEquals(true, entry.ok());
        assertEquals(params, entry.params());
        assertNotNull(entry.at());
    }
    @Test
    void playbackDoesNotInterruptRecording() {
        var flows = mock(com.zwbd.agentnexus.sdui.orchestration.runtime.FlowRuntimeService.class);
        var streams = mock(com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.class);
        dispatcher.setPageRuntime(null, null, null, null, flows, streams);
        when(streams.directionOf(DEVICE)).thenReturn(com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.UPLINK);
        assertFalse(dispatcher.dispatch(DEVICE, V2Names.AUDIO_START, Map.of()).ok());
        verify(requests, never()).send(DEVICE, V2Names.AUDIO_CAPTURE_STOP, Map.of());
        verify(streams, never()).abort(anyString(), anyString());
        verifyNoInteractions(flows, audio);
    }

    @Test
    void failedStopDoesNotReleaseOldResourceOrStartNewAudio() {
        var flows = mock(com.zwbd.agentnexus.sdui.orchestration.runtime.FlowRuntimeService.class);
        var streams = mock(com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.class);
        dispatcher.setPageRuntime(null, new com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry(
                mock(com.zwbd.agentnexus.sdui.scene.TerminalSceneStore.class), capabilities), null, null, flows, streams);
        when(streams.directionOf(DEVICE)).thenReturn(com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService.Direction.UPLINK);
        when(requests.send(DEVICE, V2Names.AUDIO_CAPTURE_STOP, Map.of()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("timeout")));
        assertFalse(dispatcher.dispatch(DEVICE, V2Names.AUDIO_START, Map.of()).ok());
        verify(streams, never()).abort(anyString(), anyString());
        verifyNoInteractions(flows, audio);
    }

    @Test
    void ordinaryDisplayUsesOuterTemporaryScopeAndStudioDisplayStartsItsOwn() {
        var pages = mock(com.zwbd.agentnexus.sdui.scene.TerminalSceneService.class);
        var registry = new com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry(
                mock(com.zwbd.agentnexus.sdui.scene.TerminalSceneStore.class), capabilities);
        dispatcher.setPageRuntime(pages, registry, null, null, null, null);
        when(display.sendSection(eq(DEVICE), any(), isNull()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        assertTrue(dispatcher.ordinaryOperation(() -> dispatcher.dispatch(DEVICE, V2Names.DISPLAY_SECTION_SET,
                Map.of("section", Map.of("sectionType", "text_section", "fields", Map.of("text", "ok"))))).ok());
        verify(pages, never()).finishTemporary(anyString(), anyBoolean(), anyInt());
        assertTrue(dispatcher.dispatch(DEVICE, V2Names.DISPLAY_SECTION_SET,
                Map.of("section", Map.of("sectionType", "text_section", "fields", Map.of("text", "ok")))).ok());
        verify(pages).finishTemporary(DEVICE, true, 10);
    }

}
