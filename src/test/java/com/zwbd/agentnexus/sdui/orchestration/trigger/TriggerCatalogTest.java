package com.zwbd.agentnexus.sdui.orchestration.trigger;

import com.zwbd.agentnexus.sdui.orchestration.model.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class TriggerCatalogTest {
    @Test
    void rejectsSamePhysicalTriggerAcrossDifferentPagesOfOneBusiness() {
        var definition = BusinessDefinition.of("biz", "business", "", DeviceSlots.LOCAL_ONLY,
                List.of(new UiResource("a", DeviceRole.LOCAL, "text_section", Map.of()),
                        new UiResource("b", DeviceRole.LOCAL, "text_section", Map.of())),
                List.of(Flow.of("a", FlowEntry.device("a", "button.pwr.short_press"), List.of()),
                        Flow.of("b", FlowEntry.device("b", "button.pwr.short_press"), List.of())), false);
        assertThat(TriggerCatalog.compile(definition).problems()).anyMatch(problem ->
                ConfigProblem.Codes.TRIGGER_INTERACTION_DUPLICATED.equals(problem.code()));
    }
}
