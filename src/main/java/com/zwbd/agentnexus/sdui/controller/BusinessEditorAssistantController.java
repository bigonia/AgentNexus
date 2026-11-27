package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.ai.service.ModelRegistry;
import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.agent.BusinessEditorAssistantService;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionEditConflictException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/sdui/editor-assistant")
@RequiredArgsConstructor
public class BusinessEditorAssistantController {
    private final BusinessEditorAssistantService assistant;
    private final ModelRegistry models;

    public record ProposalRequest(@NotBlank @Size(max = 64) String businessId, @Min(0) int expectedRevision,
                                  @NotBlank @Size(max = 128) String draftToken, @NotBlank String model,
                                  @NotBlank @Size(max = 5000) String instruction, @NotNull Map<String, Object> definition) { }

    @GetMapping("/models")
    public ApiResponse<List<String>> models() { return ApiResponse.ok(models.getAllModels().stream().sorted().toList()); }

    @PostMapping("/proposals")
    public ApiResponse<?> propose(@Valid @RequestBody ProposalRequest request) {
        try {
            return ApiResponse.ok(assistant.propose(request.businessId(), request.expectedRevision(), request.draftToken(),
                    request.model(), request.instruction(), request.definition()));
        } catch (BusinessDefinitionEditConflictException e) { return ApiResponse.error(40900, e.getMessage()); }
        catch (IllegalArgumentException e) { return ApiResponse.error(40000, e.getMessage()); }
        catch (RuntimeException e) { return ApiResponse.error(50300, "模型生成暂不可用，请稍后重试；当前草稿未修改"); }
    }
}
