package com.zwbd.agentnexus.sdui.orchestration.plan;

import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FrozenScenePlanTest {

    @Test
    void frozenPlanDeeplySnapshotsAllOpenJsonDocuments() {
        List<Object> nestedList = new ArrayList<>(List.of("original"));
        Map<String, Object> nestedObject = new LinkedHashMap<>();
        nestedObject.put("items", nestedList);
        Map<String, Object> uiFields = new LinkedHashMap<>();
        uiFields.put("content", nestedObject);
        Map<String, Object> responseParams = new LinkedHashMap<>();
        responseParams.put("payload", nestedObject);
        Map<String, Object> sinkParams = new LinkedHashMap<>();
        sinkParams.put("payload", nestedObject);

        UiResource ui = new UiResource("main", DeviceRole.LOCAL, "text_section", uiFields);
        SceneDraft.Response response = new SceneDraft.Response("display.show", responseParams);
        FlowStep step = new FlowStep(DeviceRole.LOCAL, "display.show",
                Map.of("payload", new ValueArgument.Literal(nestedObject)), Map.of(), null, Map.of());
        PlanStep planStep = PlanStep.sink(step, "flow", 0, "display.show", sinkParams);
        FrozenScenePlan plan = new FrozenScenePlan(null,
                List.of(new SceneDraft("scene", "flow", List.of(new SceneDraft.Binding(
                        SceneDraft.TriggerKind.DEVICE, "button.ok", List.of(response))))),
                List.of(planStep), List.of(ui));

        nestedList.set(0, "mutated");
        uiFields.put("late", true);
        responseParams.clear();
        sinkParams.clear();
        nestedObject.put("late", true);

        assertThat(((Map<?, ?>) ui.fields().get("content")).get("late")).isNull();
        Map<?, ?> storedUi = (Map<?, ?>) ui.fields().get("content");
        assertThat(((List<?>) storedUi.get("items")).get(0)).isEqualTo("original");
        Map<?, ?> storedResponseParams = plan.scenes().get(0).bindings().get(0).responses().get(0).params();
        assertThat(storedResponseParams.containsKey("payload")).isTrue();
        assertThat(((Map<?, ?>) storedResponseParams.get("payload")).get("late")).isNull();
        assertThat(plan.platformSteps().get(0).params()).containsKey("payload");
        ValueArgument argument = plan.platformSteps().get(0).step().with().get("payload");
        assertThat(argument).isInstanceOf(ValueArgument.Literal.class);
        assertThat(((Map<?, ?>) ((ValueArgument.Literal) argument).value()).containsKey("items")).isTrue();

        List<?> storedItems = (List<?>) ((Map<?, ?>) ui.fields().get("content")).get("items");
        assertThatThrownBy(() -> ((List<Object>) storedItems).add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsNonJsonPlanPayloads() {
        assertThatThrownBy(() -> new SceneDraft.Response("display.show", Map.of("bad", new Object())))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> PlanStep.sink(null, "flow", 0, "action", Map.of("bad", new Object())))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
