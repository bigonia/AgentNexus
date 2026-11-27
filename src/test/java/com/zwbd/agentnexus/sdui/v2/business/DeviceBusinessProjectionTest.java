package com.zwbd.agentnexus.sdui.v2.business;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class DeviceBusinessProjectionTest {
    @Test
    void primaryWinsAndUnmatchedButtonsReachFirstSecondaryOnly() {
        var primary = state("a", List.of(button("button.pwr.short_press", "a-pwr")));
        var second = state("b", List.of(button("button.pwr.short_press", "b-pwr"),
                button("button.plus.short_press", "b-plus")));
        var third = state("c", List.of(button("button.plus.short_press", "c-plus")));
        var projection = DeviceBusinessProjection.compose("device", Map.of("a", primary, "b", second, "c", third),
                List.of("c", "b", "a"));

        assertThat(projection.findScene("a").bindings()).containsExactly(
                button("button.pwr.short_press", "a-pwr"), button("button.plus.short_press", "b-plus"));
        assertThat(projection.findScene("b").bindings()).containsExactlyElementsOf(second.config().triggers());
        assertThat(projection.findScene("c").bindings()).containsExactlyElementsOf(third.config().triggers());
        assertThat(projection.toWireBody()).containsOnlyKeys("scenes");
    }

    @Test
    void removalPreservesRemainingRulesAndNewOrderRebuildsPriority() {
        var a = state("a", List.of(button("button.pwr.short_press", "a-pwr")));
        var b = state("b", List.of(button("button.pwr.short_press", "b-pwr")));
        var reordered = DeviceBusinessProjection.compose("device", Map.of("a", a, "b", b), List.of("a", "b"));
        assertThat(reordered.findScene("b").bindings()).containsExactly(button("button.pwr.short_press", "b-pwr"));
        var removed = DeviceBusinessProjection.compose("device", Map.of("a", a), List.of("a"));
        assertThat(removed.scenes()).containsExactlyElementsOf(a.config().scenes());
    }

    @Test
    void executionBindingsRemainAvailableWithoutRunningFromPhysicalInput() {
        TriggerBinding execution = new TriggerBinding("button.pwr.short_press", TriggerSource.PLATFORM,
                "execute-a", List.of(ResponseStep.of("feedback.rgb.off")));
        var a = state("a", List.of(button("button.pwr.short_press", "route-a"), execution));
        var projection = DeviceBusinessProjection.compose("device", Map.of("a", a), List.of("a"));
        assertThat(projection.findBindingByToken("execute-a")).isEqualTo(execution);
        assertThat(projection.findScene("a").bindings().stream().filter(binding -> !binding.isPlatformTrigger())
                .flatMap(binding -> binding.responses().stream()).map(ResponseStep::action))
                .containsExactly("business.interaction");
    }

    @Test
    void menuScenesKeepNativeShortPressesAndRetainLongPressRoutes() {
        var a = new BusinessConfigService.ActiveBusinessState(new BusinessConfig("device", 1,
                List.of(new BusinessScene("a", "menu-ui:home", List.of(
                        button("button.pwr.short_press", "short"),
                        button("button.plus.short_press", "plus"),
                        button("button.pwr.long_press", "long"))))), Instant.now(), true, "a");
        var projection = DeviceBusinessProjection.compose("device", Map.of("a", a), List.of("a"));
        assertThat(projection.findScene("a").bindings())
                .containsExactly(button("button.pwr.long_press", "long"));
    }

    private static TriggerBinding button(String trigger, String token) {
        return new TriggerBinding(trigger, TriggerSource.PHYSICAL, null,
                List.of(ResponseStep.of("business.interaction", Map.of("token", token))));
    }

    private static BusinessConfigService.ActiveBusinessState state(String id, List<TriggerBinding> bindings) {
        return new BusinessConfigService.ActiveBusinessState(new BusinessConfig("device", 1,
                List.of(new BusinessScene(id, "flow", bindings))), Instant.now(), true, id);
    }
}
