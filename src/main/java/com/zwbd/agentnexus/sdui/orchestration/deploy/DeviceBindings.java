package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.LinkedHashSet;
import java.util.List;

/** Device identity assignments frozen into one deployment. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DeviceBindings(String local, List<String> targets) {
    public DeviceBindings {
        local = normalize(local, "local");
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        if (targets != null) {
            for (String target : targets) {
                String id = normalize(target, "target");
                if (id == null) throw new IllegalArgumentException("deployment target device id must not be null");
                if (id.equals(local)) throw new IllegalArgumentException("deployment local and target devices must be distinct");
                if (!normalized.add(id)) throw new IllegalArgumentException("deployment target device ids must be unique: " + id);
            }
        }
        targets = List.copyOf(normalized);
    }

    private static String normalize(String deviceId, String slot) {
        if (deviceId == null) {
            return null;
        }
        String normalized = deviceId.strip();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("deployment " + slot + " device id must not be blank");
        }
        return normalized;
    }
}
