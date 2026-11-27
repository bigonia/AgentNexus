package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionEditConflictException;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class BusinessEditorAssistantService {
    private final BusinessAuthoringService authoring;
    private final ResourceCatalogService materials;
    private final BusinessDraftGenerator generator;

    public record Proposal(String draftToken, int baseRevision, BusinessAuthoringService.Review review,
                           List<BusinessAuthoringService.Change> changes) { }

    public Proposal propose(String businessId, int revision, String draftToken, String model, String instruction,
                            Map<String, Object> definition) {
        var base = review(businessId, revision, definition);
        if (!base.revisionMatches()) throw new BusinessDefinitionEditConflictException(businessId);
        var context = Map.<String, Object>of("instruction", instruction, "currentDraft", base.definition(),
                "contract", authoring.editorContract(), "currentProblems", base.validation().problems(),
                "imageMaterials", materials.list("image").stream().limit(100).toList(),
                "audioMaterials", materials.list("audio").stream().limit(100).toList());
        Map<String, Object> candidate = generator.generate(model, context);
        var checked = review(businessId, revision, candidate);
        return new Proposal(draftToken, revision, checked, BusinessAuthoringService.compare(base.definition(), checked.definition()));
    }

    private BusinessAuthoringService.Review review(String id, int revision, Map<String, Object> definition) {
        return (BusinessAuthoringService.Review) authoring.execute("review_business",
                Map.of("businessId", id, "expectedRevision", revision, "definition", definition));
    }
}
