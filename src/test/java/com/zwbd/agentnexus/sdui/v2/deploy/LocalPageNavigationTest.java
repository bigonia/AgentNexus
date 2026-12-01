package com.zwbd.agentnexus.sdui.v2.deploy;

import com.zwbd.agentnexus.sdui.orchestration.model.*;
import com.zwbd.agentnexus.sdui.orchestration.plan.*;
import com.zwbd.agentnexus.sdui.orchestration.trigger.*;
import com.zwbd.agentnexus.sdui.v2.business.ResponseStep;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LocalPageNavigationTest {
    private String page(String key) { return SceneIdentity.pageId("home_demo", key); }
    private PlanStep show(String flow, String target) {
        return PlanStep.platform(new FlowStep(DeviceRole.LOCAL, "ui.show", Map.of(), Map.of(), target, Map.of()), flow, 0, "platform display");
    }
    private FrozenScenePlan plan(List<SceneDraft> scenes, List<PlanStep> steps, boolean initialization) {
        var entries = List.of(TriggerEntry.device("open_menu", "dash", "button.pwr.short_press"),
                TriggerEntry.device("samples", "menu", "menu.item.1"),
                TriggerEntry.device("text", "samples", "menu.item.1"),
                TriggerEntry.device("status", "samples", "menu.item.2"),
                TriggerEntry.device("back", "samples", "menu.item.3"));
        return new FrozenScenePlan(TriggerCatalog.ofFrozen("home_demo", entries, initialization ? "init" : null), scenes, steps, List.of());
    }
    @Test void restoredPlatformFlowsHaveParentsOnEveryNativeLevel() {
        var plan = plan(List.of(), List.of(show("init", "dash"), show("open_menu", "menu"),
                show("samples", "samples"), show("text", "text"), show("status", "status"), show("back", "menu")), true);
        var links = LocalPageNavigation.parents(plan, Set.of(page("dash"), page("menu"), page("samples"), page("text"), page("status")), page("dash"));
        assertEquals(Map.of(page("menu"), page("dash"), page("samples"), page("menu"),
                page("text"), page("samples"), page("status"), page("samples")), links);
        assertFalse(links.containsKey(page("dash")), "root and explicit back edge must never form a cycle");
    }
    @Test void localAndPlatformPathsShareOneParentTree() {
        var local = new SceneDraft("open", "open_menu", List.of(new SceneDraft.Binding(SceneDraft.TriggerKind.DEVICE,
                "button.pwr.short_press", List.of(new SceneDraft.Response(ResponseStep.PAGE, Map.of("page_id", page("menu")))))));
        var plan = plan(List.of(local), List.of(show("samples", "samples"), show("text", "text")), false);
        var links = LocalPageNavigation.parents(plan, Set.of(page("dash"), page("menu"), page("samples"), page("text")), page("dash"));
        assertEquals(page("dash"), links.get(page("menu")));
        assertEquals(page("menu"), links.get(page("samples")));
        assertEquals(page("samples"), links.get(page("text")));
    }
    @Test void uninstalledTargetsDoNotCreateDanglingParents() {
        var plan = plan(List.of(), List.of(show("open_menu", "menu"), show("samples", "samples")), true);
        var links = LocalPageNavigation.parents(plan, Set.of(page("dash"), page("menu")), page("dash"));
        assertEquals(Map.of(page("menu"), page("dash")), links);
    }
}
