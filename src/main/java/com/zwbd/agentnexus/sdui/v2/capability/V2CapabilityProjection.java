package com.zwbd.agentnexus.sdui.v2.capability;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import java.util.List;

/** Projects the validated v2 wire schema into the orchestration-facing capability model. */
public final class V2CapabilityProjection {
    private V2CapabilityProjection() { }

    public static DeviceCapabilities from(CapabilitySchemaV2 schema) {
        if (schema == null) return null;
        var actions = schema.actions() == null ? null : schema.actions().stream()
                .map(action -> new DeviceCapabilities.Action(action.name(),
                        action.params() == null ? null : action.params().stream()
                                .map(param -> new DeviceCapabilities.Parameter(param.name(), param.type(),
                                        param.required(), param.min(), param.max(), param.values())).toList(),
                        action.usableIn())).toList();
        DeviceCapabilities.Ui ui = schema.surface() == null || schema.surface().ui() == null ? null
                : new DeviceCapabilities.Ui(schema.surface().ui().sectionTypes(),
                        schema.surface().ui().menuNativeInput());
        return new DeviceCapabilities(actions,
                schema.surface() == null ? null : new DeviceCapabilities.Surface(ui,
                        schema.surface().ui() == null ? List.of() : schema.surface().ui().viewModes()));
    }
}
