package com.zwbd.agentnexus.sdui.resource.creation;

import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.runtime.InvocationScope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;

/** Adapter for Studio's value syntax; content and device execution remain shared. */
@Service
@RequiredArgsConstructor
public class StudioCreationService {
    private final CreationExecutionService creations;

    public static boolean handles(String action) { return action.equals("light.sequence") || action.equals("display.canvas"); }

    public CreationExecutionService.Resolved resolve(FlowStep step, InvocationScope scope) {
        if (!(step.with().get("creationId") instanceof ValueArgument.Literal literal) || !(literal.value() instanceof String id))
            throw new IllegalArgumentException("creationId必须固定引用一个作品版本，不能使用产物引用");
        var overrides = new LinkedHashMap<String, Object>();
        for (String key : List.of("repeat", "brightness")) {
            var value = step.with().get(key);
            if (value instanceof ValueArgument.Literal fixed) overrides.put(key, fixed.value());
            else if (value != null && scope != null) overrides.put(key, scope.resolve(value));
        }
        return creations.resolve(id, step.action().equals("light.sequence") ? "light_sequence" : "canvas", overrides);
    }

    public void preflight(String device, FlowStep step, boolean known) { creations.preflight(device, resolve(step, null), known); }

    public ContentExecutionResult execute(String device, FlowStep step, InvocationScope scope, String sceneId) {
        return creations.execute(device, resolve(step, scope), sceneId, () -> { });
    }
}
