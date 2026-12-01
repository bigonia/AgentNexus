package com.zwbd.agentnexus.sdui.orchestration.plan;

import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.MenuInteraction;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Validated, protocol-neutral in-memory view of one persisted frozen deployment plan. */
public record FrozenScenePlan(TriggerCatalog triggers,
                              List<SceneDraft> scenes,
                              List<PlanStep> platformSteps,
                              List<UiResource> uis) {
    public FrozenScenePlan {
        scenes = scenes == null ? List.of() : List.copyOf(scenes);
        platformSteps = platformSteps == null ? List.of() : List.copyOf(platformSteps);
        uis = uis == null ? List.of() : List.copyOf(uis);
    }

    public Optional<UiResource> initialUiOf(DeviceRole role) {
        if (role == null || triggers.initializationFlowKey() == null) return Optional.empty();
        return platformSteps.stream().filter(step -> triggers.initializationFlowKey().equals(step.flowKey()))
                .filter(step -> step.step().isUiShow()).map(step -> step.step().ui())
                .flatMap(key -> uis.stream().filter(ui -> key.equals(ui.key()) && ui.owner() == role)).findFirst();
    }

    public String initialSceneId() {
        return scenes.stream().findFirst().map(SceneDraft::id).orElse(null);
    }

    /** Physical bindings sharing a page are activated together, independent of the source flow. */
    public String sceneIdForUi(String uiKey) {
        if (uiKey == null) return null;
        return triggers.entries().stream().anyMatch(entry -> entry.isDevice() && uiKey.equals(entry.ui())
                && scenes.stream().anyMatch(scene -> entry.flowKey().equals(scene.name())))
                ? SceneIdentity.idForUi(triggers.businessId(), uiKey) : null;
    }

    /** Actual grouped UI scenes plus external/menu execution scenes in the terminal projection. */
    public int projectedSceneCount() {
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        scenes.forEach(scene -> {
            var entry = triggers.entries().stream().filter(value -> scene.name().equals(value.flowKey()))
                    .findFirst().orElse(null);
            // Device entries (buttons and menu confirmations) all bind to their page's scene.
            ids.add(entry != null && entry.isDevice()
                    ? SceneIdentity.idForUi(triggers.businessId(), entry.ui()) : scene.id());
        });
        return ids.size();
    }

    public Map<String, UiResource> uisByKey() {
        Map<String, UiResource> result = new LinkedHashMap<>();
        uis.forEach(ui -> result.put(ui.key(), ui));
        return Map.copyOf(result);
    }
}
