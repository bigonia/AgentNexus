package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.orchestration.debug.BusinessInteractionDebugService;
import com.zwbd.agentnexus.sdui.orchestration.debug.BusinessInteractionDebugService.ContinueRequest;
import com.zwbd.agentnexus.sdui.orchestration.debug.BusinessInteractionDebugService.Result;
import com.zwbd.agentnexus.sdui.orchestration.debug.BusinessInteractionDebugService.Status;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;


/** HTTP adapter for the diagnostic direct-continuation use case. */
@RestController
@RequestMapping("/api/v1/sdui/debug/business-interactions")
@RequiredArgsConstructor
public class BusinessInteractionDebugController {

    private final BusinessInteractionDebugService interactions;

    @PostMapping("/continue")
    public ApiResponse<BusinessInteractionDebugService.ContinuationData> continueFlow(
            @RequestBody ContinueRequest request) {
        Result result = interactions.continueFlow(request);
        if (result.status() == Status.INVALID_REQUEST) {
            return ApiResponse.error(40000, result.error());
        }
        if (result.status() == Status.DEPLOYMENT_NOT_ACTIVE) {
            return ApiResponse.error(40401, result.error());
        }
        return ApiResponse.ok(result.data());
    }
}
