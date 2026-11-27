package com.zwbd.agentnexus.sdui.orchestration.edit;

import com.zwbd.agentnexus.sdui.orchestration.validate.ActionContractSource;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiCatalog;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.orchestration.validate.ValueTable;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

/** Builds the editor's unified UI/value resource drawer from the current draft. */
@Service
@RequiredArgsConstructor
public class BusinessEditorResourceQueryService {

    private final BusinessEditorService editor;
    private final ActionContractSource contracts;
    private final UiTemplateCatalog sectionTypes;

    public record ResourceDrawer(String businessId, List<UiResourceItem> uis, List<ValueResourceItem> values) { }

    public record UiResourceItem(String kind, String key, String owner, String template, boolean initial,
                                 String origin, List<String> referencedBy) { }

    public record ValueResourceItem(String kind, String name, String type, String flowKey, String origin,
                                    boolean fromTrigger, Integer stepIndex, @JsonProperty("transient") boolean transientValue) { }

    public Optional<ResourceDrawer> resources(String businessId) {
        BusinessDefinition definition = editor.current(businessId);
        if (definition == null) {
            return Optional.empty();
        }

        List<UiResourceItem> uis = new java.util.ArrayList<>();
        for (UiCatalog.UiEntry entry : UiCatalog.compile(definition, sectionTypes).catalog().entries()) {
            uis.add(new UiResourceItem("ui", entry.key(), entry.owner() == null ? null : entry.owner().id(),
                    entry.template(), entry.initial(), "uis", entry.referencedBy()));
        }

        List<ValueResourceItem> values = new java.util.ArrayList<>();
        ValueTable table = ValueTable.build(definition, contracts);
        table.factsByFlow().forEach((flowKey, entries) -> entries.forEach(entry ->
                values.add(new ValueResourceItem("value", entry.name(), entry.type(), flowKey,
                        entry.origin(), entry.fromTrigger(), entry.fromTrigger() ? -1 : entry.stepIndex(), true))));

        return Optional.of(new ResourceDrawer(businessId, uis, values));
    }

}
