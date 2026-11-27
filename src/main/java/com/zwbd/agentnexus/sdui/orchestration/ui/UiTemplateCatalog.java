package com.zwbd.agentnexus.sdui.orchestration.ui;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Read-only template metadata required to validate and present business UI resources. */
public interface UiTemplateCatalog {

    record Field(String name, String type, String label, Object defaultValue,
                 Number min, Number max, List<String> options, String description,
                 boolean required, boolean parameterizable, List<Field> children) {
    }

    record Template(String type, String displayName, boolean interactive,
                    List<Field> displayFields, Map<String, Integer> constraints) {
    }

    Optional<Template> get(String type);

    boolean isValidType(String type);

    Set<String> allTypes();

    Map<String, Template> all();

    Map<String, Template> forDevice(String deviceId);
}
