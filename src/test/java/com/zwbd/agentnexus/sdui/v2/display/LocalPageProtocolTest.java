package com.zwbd.agentnexus.sdui.v2.display;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.orchestration.compile.SceneCompiler;
import com.zwbd.agentnexus.sdui.orchestration.model.*;
import com.zwbd.agentnexus.sdui.orchestration.plan.SceneIdentity;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry;
import com.zwbd.agentnexus.sdui.v2.business.*;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.*;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LocalPageProtocolTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private LocalPageService service(PlatformRequestService requests, BusinessPage... pages) {
        var connections = mock(DeviceConnectionRegistry.class);
        when(connections.isCurrent("dev", 1)).thenReturn(true);
        var service = new LocalPageService(connections, mock(DeviceTaskExecutor.class), mock(DeviceTenantScope.class),
                mock(DisplaySessionService.class), mock(SectionViewResolver.class), mock(TerminalSceneRegistry.class));
        service.setRequests(requests);
        service.staging("dev", new BusinessConfig("dev", 1, List.of(), List.of(pages), pages.length == 0 ? null : pages[0].pageId()), "r1");
        service.applied("dev", true);
        return service;
    }
    private BusinessPage page(String id, String key) {
        var page = LocalPageLayout.declare(id, null, null, Map.of("type", "text_section", "title", "Old title", "text", "Old text"));
        return new BusinessPage(id, null, null, page.body(), page.values(), key);
    }
    @Test void differentUnboundResultPagesKeepTheirIdentity() {
        var service = service(mock(PlatformRequestService.class), page("page-a", "a"), page("page-b", "b"));
        var result = service.matching("dev", null, "b", Map.of("type", "text_section", "title", "New title", "text", "New text"));
        assertEquals("page-b", result.orElseThrow().pageId());
        assertTrue(service.matching("dev", null, null, Map.of("type", "text_section", "title", "x", "text", "y")).isEmpty());
    }
    @Test void lateFrontReportCannotUndoAToBToA() {
        var service = service(mock(PlatformRequestService.class), page("a", "a"));
        service.observed(event("a", 1, 1)); service.observed(event("b", 2, 2)); service.observed(event("a", 3, 3));
        service.observed(event("b", 2, 2));
        assertEquals("a", service.front("dev").orElseThrow().pageId());
        assertEquals(3, service.front("dev").orElseThrow().frontSeq());
        assertFalse(service.interaction("dev", 1, mapper.valueToTree(Map.of("session_id", "0123456789abcdef", "revision", "r1", "front_seq", 1)), () -> fail("stale entry")));
    }
    private V2Contexts.EventContext event(String page, long seq, long state) {
        return new V2Contexts.EventContext("dev", 1, "display.page.state", mapper.valueToTree(Map.of("session_id", "0123456789abcdef",
                "revision", "r1", "page_id", page, "scene_id", "", "local", true, "front_seq", seq, "state_seq", state, "data_revision", 0)));
    }
    @Test void concurrentPatchesKeepBothFieldUpdatesAndUseDistinctRevisions() {
        var requests = mock(PlatformRequestService.class);
        List<Map<String, Object>> bodies = new ArrayList<>();
        var first = new CompletableFuture<PlatformRequestService.Outcome>();
        when(requests.send(eq("dev"), eq("display.page.patch"), any())).thenAnswer(call -> {
            @SuppressWarnings("unchecked") var body = (Map<String, Object>) call.getArgument(2);
            bodies.add(body);
            return bodies.size() == 1 ? first : CompletableFuture.completedFuture(PlatformRequestService.Outcome.success());
        });
        when(requests.send(eq("dev"), eq("display.page.show"), any())).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        var page = page("a", "a");
        String title = ((String) page.body().get("title")).replace("{", "").replace("}", "");
        String text = ((String) page.body().get("text")).replace("{", "").replace("}", "");
        var service = service(requests, page);
        var one = service.patch("dev", "a", Map.of(title, "New title"));
        var two = service.patch("dev", "a", Map.of(text, "New text"));
        assertEquals(1, bodies.size());
        first.complete(PlatformRequestService.Outcome.success());
        assertTrue(one.join().ok()); assertTrue(two.join().ok());
        assertEquals(List.of(1L, 2L), bodies.stream().map(body -> body.get("data_revision")).toList());
        service.display("dev", page, Map.of("type", "text_section", "title", "New title", "text", "New text")).join();
        assertEquals(2, bodies.size(), "already committed combined values must not need a third patch");
    }
    @Test void failedUnknownPatchDoesNotGuessTheTerminalValues() {
        var requests = mock(PlatformRequestService.class);
        when(requests.send(eq("dev"), eq("display.page.patch"), any())).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("timeout")));
        var page = page("a", "a"); var service = service(requests, page);
        String name = page.values().keySet().iterator().next();
        service.patch("dev", "a", Map.of(name, "New")).join();
        assertEquals("page_values_unknown_reinstall_required", service.patch("dev", "a", Map.of(name, "Next")).join().error());
        verify(requests, times(1)).send(eq("dev"), eq("display.page.patch"), any());
    }
    @Test void menuPageSwitchCompilesLocallyButNeverCrossesAPlatformBoundary() {
        var first = new UiResource("menu", DeviceRole.LOCAL, "menu_section", Map.of("items", List.of(Map.of("label", "Result", "token", "@select"))));
        var second = new UiResource("result", DeviceRole.LOCAL, "text_section", Map.of("text", "Result"));
        var show = new FlowStep(DeviceRole.LOCAL, "ui.show", Map.of(), Map.of(), "result", Map.of());
        var flow = Flow.of("select", FlowEntry.device("menu", "menu.item.1"), List.of(show, FlowStep.platformStep("platform.callback"), show));
        var definition = BusinessDefinition.of("biz", "Demo", "", DeviceSlots.LOCAL_ONLY, List.of(first, second), List.of(flow), false);
        var schema = new DeviceCapabilities(List.of(new DeviceCapabilities.Action("display.section.set", List.of(), List.of("request"))),
                new DeviceCapabilities.Surface(new DeviceCapabilities.Ui(List.of("menu_section", "text_section"), Map.of())));
        var compiled = SceneCompiler.compile(definition, TriggerCatalog.compile(definition).catalog(), DeviceRole.LOCAL, schema);
        assertTrue(compiled.ok(), compiled.messages().toString());
        var steps = compiled.scenes().get(0).bindings().get(0).responses();
        assertEquals("display.page.show", steps.get(0).action());
        assertEquals(SceneIdentity.pageId("biz", "result"), steps.get(0).params().get("page_id"));
        assertEquals(List.of(1, 2), compiled.platformSteps().stream().map(step -> step.stepIndex()).toList());
        assertEquals(Map.of("do", "page", "name", SceneIdentity.pageId("biz", "result")), new ResponseStep(steps.get(0).action(), steps.get(0).params()).toWire());
    }
    @Test void localMenuBindingValidatesAgainstTheNormalizedTerminalDeclaration() {
        var binding = new TriggerBinding("menu.select.open", TriggerSource.MENU, null, List.of(ResponseStep.page("a")));
        var config = new BusinessConfig("dev", 1, List.of(new BusinessScene("rules", List.of(binding))), List.of(page("a", "a")), "a");
        var schema = new com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2("lcd085.v3", "12", "LCD_085",
                List.of(new com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2.TriggerSpec("menu.select", "menu", true, 4)),
                List.of(new com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2.ActionSpec("display.page.show", List.of(), List.of("request"))), null);
        var result = new BusinessConfigValidator(new com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties()).validate(schema, config);
        assertTrue(result.ok(), result.errorSummary());
    }

    @Test void installingRulesDuringNavigationAdvancesTheSameCallerContext() {
        var service = service(mock(PlatformRequestService.class), page("a", "a"));
        boolean accepted = service.interaction("dev", 1, mapper.valueToTree(Map.of("session_id", "0123456789abcdef",
                "revision", "r1", "front_seq", 1)), () -> {
            service.staging("dev", new BusinessConfig("dev", 2, List.of()), "r2");
            service.applied("dev", true);
            assertEquals("r2", service.currentExpected("dev").get("revision"));
            assertEquals(2L, service.currentExpected("dev").get("front_seq"));
        });
        assertTrue(accepted);
        assertNull(service.currentExpected("dev"));
    }

    @Test void persistedDirectoryAndPageStepsRoundTrip() {
        var binding = new TriggerBinding("menu.select.open", TriggerSource.MENU, null, List.of(ResponseStep.page("a")));
        var config = new BusinessConfig("dev", 1, List.of(new BusinessScene("rules", List.of(binding))), List.of(page("a", "a")), "a");
        var restored = BusinessConfig.fromPersisted("dev", config.toPersisted());
        assertEquals(config, restored);
        assertNotEquals(config.toWireBody().get("revision"), config.toWireBody().get("revision"));
    }
}
