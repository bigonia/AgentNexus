package com.zwbd.agentnexus.sdui.orchestration.plan;

import com.zwbd.agentnexus.sdui.orchestration.json.JsonValues;

import java.util.List;
import java.util.Map;

/** Protocol-neutral scene configuration produced by compilation and frozen into a deployment plan. */
public record SceneDraft(String id, String name, List<Binding> bindings) {
    public static final String ACTION_INTERACTION_REPORT = "business.interaction";

    public SceneDraft {
        bindings = bindings == null ? List.of() : List.copyOf(bindings);
    }

    public enum TriggerKind { EXTERNAL, DEVICE }

    public record Binding(TriggerKind kind, String name, List<Response> responses) {
        public Binding {
            responses = responses == null ? List.of() : List.copyOf(responses);
        }
    }

    public record Response(String action, Map<String, Object> params) {
        public Response {
            params = JsonValues.immutableObject(params);
        }
    }
}
