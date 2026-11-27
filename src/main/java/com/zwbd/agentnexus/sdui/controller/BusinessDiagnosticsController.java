package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService.ActionProjection;
import com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService.ActionsDiagnostics;
import com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService.CompileDiagnostics;
import com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService.ProviderDiagnostics;
import com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService.ScreenDiagnostics;
import com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService.UiDiagnostics;
import com.zwbd.agentnexus.sdui.orchestration.diagnostics.BusinessDiagnosticsService.ValidationDiagnostics;

/** HTTP adapter for read-only business diagnostics and catalogs. */
@RestController
@RequestMapping("/api/v1/sdui")
@RequiredArgsConstructor
public class BusinessDiagnosticsController {

    private final BusinessDiagnosticsService diagnostics;

    @GetMapping("/businesses/{businessId}/diagnostics/uis")
    public ApiResponse<UiDiagnostics> uis(@PathVariable String businessId) {
        return diagnostics.uis(businessId).map(ApiResponse::ok)
                .orElseGet(() -> notFound(businessId));
    }

    @GetMapping("/businesses/{businessId}/diagnostics/screens")
    public ApiResponse<ScreenDiagnostics> screens(@PathVariable String businessId) {
        return diagnostics.screens(businessId).map(ApiResponse::ok)
                .orElseGet(() -> notFound(businessId));
    }

    @GetMapping("/businesses/{businessId}/diagnostics/compile")
    public ApiResponse<CompileDiagnostics> compile(@PathVariable String businessId,
                                                     @RequestParam(required = false) String deviceId,
                                                     @RequestParam(defaultValue = "local") String role) {
        return diagnostics.compile(businessId, deviceId, role).map(ApiResponse::ok)
                .orElseGet(() -> notFound(businessId));
    }

    @GetMapping("/businesses/{businessId}/diagnostics/validate")
    public ApiResponse<ValidationDiagnostics> validate(@PathVariable String businessId,
                                                      @RequestParam(defaultValue = "0") int occupiedLocal,
                                                      @RequestParam(defaultValue = "0") int occupiedTarget) {
        return diagnostics.validate(businessId, occupiedLocal, occupiedTarget).map(ApiResponse::ok)
                .orElseGet(() -> notFound(businessId));
    }

    @PostMapping("/businesses/{businessId}/diagnostics/validate-draft")
    public ApiResponse<ValidationDiagnostics> validateDraft(@PathVariable String businessId,
                                                             @RequestBody java.util.Map<String, Object> definition,
                                                             @RequestParam(defaultValue = "0") int occupiedLocal,
                                                             @RequestParam(defaultValue = "0") int occupiedTarget) {
        try {
            return ApiResponse.ok(diagnostics.validateDraft(businessId, definition, occupiedLocal, occupiedTarget));
        } catch (IllegalArgumentException e) {
            return ApiResponse.error(40000, "配置无法解析: " + e.getMessage());
        }
    }

    @GetMapping("/actions/catalog")
    public ApiResponse<ActionsDiagnostics> actions(@RequestParam(required = false) String deviceId) {
        return ApiResponse.ok(diagnostics.actions(deviceId));
    }

    @GetMapping("/actions/catalog/{action}")
    public ApiResponse<ActionProjection> action(@PathVariable String action,
                                                    @RequestParam(required = false) String deviceId) {
        return diagnostics.action(action, deviceId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "动作未登记: " + action));
    }

    @GetMapping("/actions/providers")
    public ApiResponse<ProviderDiagnostics> providers() {
        return ApiResponse.ok(diagnostics.providers());
    }

    private static <T> ApiResponse<T> notFound(String businessId) {
        return ApiResponse.error(40400, "business definition not found: " + businessId);
    }
}
