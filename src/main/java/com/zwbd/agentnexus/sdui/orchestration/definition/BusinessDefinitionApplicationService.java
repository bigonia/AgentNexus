package com.zwbd.agentnexus.sdui.orchestration.definition;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Application use cases for storing and reading the editable business definition. */
@Service
@RequiredArgsConstructor
public class BusinessDefinitionApplicationService {

    public record Summary(String businessId, String name, String description, int revision, int uis,
                          List<String> flows, boolean mirror) { }
    public record Detail(String businessId, String name, String description, int revision, int uis,
                         List<String> flows, boolean mirror, Map<String, Object> definition) { }

    private final BusinessDefinitionStore definitions;
    private final BusinessDeploymentStore deployments;

    public Detail save(String businessId, int expectedRevision, Map<String, Object> payload) {
        return save(businessId, expectedRevision, payload, "api");
    }

    public Detail save(String businessId, int expectedRevision, Map<String, Object> payload, String sourceName) {
        if (expectedRevision < 0) {
            throw new IllegalArgumentException("expectedRevision must be zero or greater");
        }
        Map<String, Object> source = new java.util.LinkedHashMap<>(payload);
        source.put("id", businessId);
        BusinessDefinitionStore.Stored stored = definitions.save(BusinessDefinitionCodec.fromMap(source), sourceName, expectedRevision);
        return detail(stored);
    }

    public List<Summary> list() {
        return definitions.list().stream().map(BusinessDefinitionApplicationService::summary).toList();
    }

    public Optional<Detail> find(String businessId) {
        return definitions.find(businessId).map(BusinessDefinitionApplicationService::detail);
    }

    public boolean delete(String businessId) {
        if (!deployments.recentOfBusiness(businessId, 1).isEmpty()) {
            throw new IllegalStateException("该业务存在部署记录，请先卸载并清理部署记录后再删除");
        }
        return definitions.delete(businessId);
    }

    private static Summary summary(BusinessDefinitionStore.Stored stored) {
        BusinessDefinition definition = stored.definition();
        return new Summary(definition.id(), definition.name(), definition.description(), stored.revision(), definition.uis().size(),
                definition.flows().stream().map(Flow::key).toList(), definition.mirror());
    }

    private static Detail detail(BusinessDefinitionStore.Stored stored) {
        Summary summary = summary(stored);
        return new Detail(summary.businessId(), summary.name(), summary.description(), summary.revision(), summary.uis(),
                summary.flows(), summary.mirror(), BusinessDefinitionCodec.toMap(stored.definition()));
    }
}
