package com.zwbd.agentnexus.sdui.v2.deploy;

import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import com.zwbd.agentnexus.sdui.orchestration.plan.SceneIdentity;
import com.zwbd.agentnexus.sdui.v2.business.ResponseStep;

import java.util.*;

/** Derives fixed parents from every frozen display path, independent of execution location. */
final class LocalPageNavigation {
    private LocalPageNavigation() {}

    static Map<String, String> parents(FrozenScenePlan plan, Set<String> installed, String initial) {
        Map<String, Set<String>> edges = new LinkedHashMap<>();
        String business = plan.triggers().businessId();
        for (var entry : plan.triggers().entries()) {
            if (!entry.isDevice()) continue;
            String from = SceneIdentity.pageId(business, entry.ui());
            if (!installed.contains(from)) continue;
            Set<String> targets = edges.computeIfAbsent(from, ignored -> new LinkedHashSet<>());
            plan.scenes().stream().filter(scene -> entry.flowKey().equals(scene.name()))
                    .flatMap(scene -> scene.bindings().stream()).flatMap(binding -> binding.responses().stream())
                    .filter(response -> ResponseStep.PAGE.equals(response.action()))
                    .map(response -> response.params().get("page_id")).filter(String.class::isInstance)
                    .map(String.class::cast).filter(installed::contains).forEach(targets::add);
            // Restored deployments and dynamic flows keep ui.show in platformSteps.
            // Their navigation relation is identical to a locally executed page step.
            plan.platformSteps().stream().filter(step -> entry.flowKey().equals(step.flowKey()))
                    .filter(step -> step.step() != null && step.step().isUiShow() && step.target() == DeviceRole.LOCAL)
                    .map(step -> SceneIdentity.pageId(business, step.step().ui()))
                    .filter(installed::contains).forEach(targets::add);
        }
        Map<String, String> parents = new LinkedHashMap<>();
        if (initial == null || !installed.contains(initial)) return parents;
        Set<String> visited = new HashSet<>(); visited.add(initial);
        Deque<String> pending = new ArrayDeque<>(); pending.add(initial);
        while (!pending.isEmpty()) {
            String from = pending.removeFirst();
            for (String to : edges.getOrDefault(from, Set.of())) {
                if (visited.add(to)) { parents.put(to, from); pending.addLast(to); }
            }
        }
        return parents;
    }
}
