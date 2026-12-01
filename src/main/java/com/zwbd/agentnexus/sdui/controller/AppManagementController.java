package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.app.api.AppAuthoringService;
import com.zwbd.agentnexus.sdui.app.installation.AppInstallationService;
import com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore;
import com.zwbd.agentnexus.sdui.app.runtime.AppRuntimeService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Management observes Agent-authored definitions and controls their frozen installations. */
@RestController
@RequestMapping("/api/v1/sdui/unified-apps")
@RequiredArgsConstructor
public class AppManagementController {
    private final AppAuthoringService authoring;
    private final AppInstallationService installation;
    private final AppInstallationStore store;
    private final AppRuntimeService runtime;

    private final com.zwbd.agentnexus.sdui.app.installation.AppDeviceService deviceApps;
    public record DeviceSettings(String homeInstallationId, java.util.List<String> order) { }

    @GetMapping("/devices/{deviceId}")
    public ApiResponse<?> deviceApps(@PathVariable String deviceId) { return ApiResponse.ok(deviceApps.list(deviceId)); }

    @PutMapping("/devices/{deviceId}")
    public ApiResponse<?> deviceSettings(@PathVariable String deviceId, @RequestBody DeviceSettings request) {
        return ApiResponse.ok(deviceApps.configure(deviceId, request.homeInstallationId(), request.order()));
    }

    @GetMapping
    public ApiResponse<?> list(@RequestParam(defaultValue = "0") int offset) {
        offset(offset); return ApiResponse.ok(authoring.execute("app_list", Map.of("offset", offset)));
    }

    @GetMapping("/{appId}")
    public ApiResponse<?> get(@PathVariable String appId, @RequestParam(required = false) Integer revision) {
        return ApiResponse.ok(authoring.execute("app_get", revision == null ? Map.of("appId", appId) : Map.of("appId", appId, "revision", revision)));
    }

    @GetMapping("/{appId}/installations")
    public ApiResponse<?> installations(@PathVariable String appId, @RequestParam(defaultValue = "0") int offset) {
        offset(offset);
        var rows = store.list(GlobalContext.getUserId(), appId, offset);
        var result = new java.util.LinkedHashMap<String, Object>();
        result.put("installations", rows.stream().limit(20).map(i -> installation.execute("app_status", Map.of("installationId", i.id()))).toList());
        if (rows.size() > 20) result.put("nextOffset", offset + 20);
        return ApiResponse.ok(result);
    }

    @PostMapping("/installations")
    public ApiResponse<?> install(@RequestBody Map<String, Object> request) {
        var tool = installation.writeTools().stream().filter(t -> "app_install".equals(t.get("name"))).findFirst().orElseThrow();
        com.zwbd.agentnexus.sdui.agent.AgentInputValidator.validate(request, (Map<?, ?>) tool.get("inputSchema"), "/request");
        return ApiResponse.ok(installation.execute("app_install", request));
    }

    @PostMapping("/installations/{id}/control")
    public ApiResponse<?> control(@PathVariable String id, @RequestBody Map<String, String> request) {
        return ApiResponse.ok(installation.execute("app_control", Map.of("installationId", id, "action", request.getOrDefault("action", ""))));
    }

    @GetMapping("/installations/{id}/runs")
    public ApiResponse<?> runs(@PathVariable String id, @RequestParam(defaultValue = "0") int offset) {
        offset(offset); return ApiResponse.ok(runtime.execute("app_runs", Map.of("installationId", id, "offset", offset)));
    }

    @GetMapping("/runs/{runId}")
    public ApiResponse<?> run(@PathVariable String runId) {
        return ApiResponse.ok(runtime.execute("app_run", Map.of("runId", runId)));
    }

    @ExceptionHandler(OperationFailure.class)
    public ApiResponse<?> failure(OperationFailure failure) {
        return ApiResponse.error(failure.status * 100, failure.getMessage(), Map.of("error", failure.code));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ApiResponse<?> invalid(IllegalArgumentException failure) { return ApiResponse.error(40000, failure.getMessage()); }

    private void offset(int value) { if (value < 0 || value > 100000) throw new IllegalArgumentException("offset 范围为0至100000"); }
}
