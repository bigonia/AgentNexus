package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionApplicationService;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionApplicationService.Detail;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionApplicationService.Summary;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionEditConflictException;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** HTTP adapter for the current editable business definition. */
@RestController
@RequestMapping("/api/v1/sdui/businesses")
@RequiredArgsConstructor
public class BusinessDefinitionController {

    public record SaveRequest(int expectedRevision, Map<String, Object> definition) { }

    private final BusinessDefinitionApplicationService definitions;

    @PutMapping("/{businessId}")
    public ApiResponse<Detail> save(@PathVariable String businessId,
                                    @RequestBody SaveRequest request) {
        try {
            return ApiResponse.ok(definitions.save(businessId, request.expectedRevision(), request.definition()));
        } catch (BusinessDefinitionEditConflictException e) {
            return ApiResponse.error(40900, e.getMessage());
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40000, "配置无法解析: " + e.getMessage());
        }
    }

    @GetMapping
    public ApiResponse<java.util.List<Summary>> list() {
        return ApiResponse.ok(definitions.list());
    }

    @GetMapping("/{businessId}")
    public ApiResponse<Detail> get(@PathVariable String businessId) {
        return definitions.find(businessId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400,
                        "business definition not found: " + businessId));
    }

    @DeleteMapping("/{businessId}")
    public ApiResponse<Boolean> delete(@PathVariable String businessId) {
        try {
            boolean deleted = definitions.delete(businessId);
            return deleted ? ApiResponse.ok(true)
                    : ApiResponse.error(40400, "business definition not found: " + businessId);
        } catch (IllegalStateException e) {
            return ApiResponse.error(40900, e.getMessage());
        }
    }

}
