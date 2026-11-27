package com.zwbd.agentnexus.sdui.capability.contract;

import java.util.List;
import java.util.Map;

/** Orchestration's read-only projection of terminal capabilities; wire parsing stays in the device adapter. */
public record DeviceCapabilities(List<Action> actions, Surface surface) {

    public record Action(String name, List<Parameter> params, List<String> usableIn) {
        public boolean usableInBinding() {
            return usableIn != null && usableIn.contains("binding");
        }
    }

    public record Parameter(String name, String type, boolean required, Integer min, Integer max, List<String> values) {
    }

    public record Surface(Ui ui, List<String> viewModes) {
        public Surface(Ui ui) {
            this(ui, List.of());
        }
    }

    public record Ui(List<String> sectionTypes, Map<String, String> menuNativeInput) {
        public Ui {
            menuNativeInput = menuNativeInput == null ? Map.of() : Map.copyOf(menuNativeInput);
        }
    }

    public Action action(String name) {
        return actions == null ? null : actions.stream().filter(action -> action.name().equals(name))
                .findFirst().orElse(null);
    }
}
