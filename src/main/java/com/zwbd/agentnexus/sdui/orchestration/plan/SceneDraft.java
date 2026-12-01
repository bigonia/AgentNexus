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

    public record Binding(TriggerKind kind, String name, List<Response> responses, boolean reportAfter) {
        public Binding(TriggerKind kind, String name, List<Response> responses) { this(kind, name, responses, false); }
        public Binding {
            responses = responses == null ? List.of() : List.copyOf(responses);
            if (responses.size() > 4) throw new IllegalArgumentException("本地业务动作不能超过4步");
            if (reportAfter && responses.stream().anyMatch(response -> ACTION_INTERACTION_REPORT.equals(response.action())))
                throw new IllegalArgumentException("report_after 与显式 emit 互斥");
        }
    }

    public record Response(String action, Map<String, Object> params,
                           com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument.Catalog resource) {
        public Response(String action, Map<String, Object> params) { this(action, params, null); }
        public Response {
            params = JsonValues.immutableObject(params);
        }
    }
}
