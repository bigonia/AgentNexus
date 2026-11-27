package com.zwbd.agentnexus.security;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin")
@RequiredArgsConstructor
public class AdminWorkspaceController {
    private final PlatformUserService users;
    private final AgentDeviceService devices;
    private final AdminWorkspaceService workspace;

    public record Claim(@NotBlank @Size(min = 6, max = 6) String claimCode, @Size(max = 100) String name) { }
    public record Assignment(@Size(max = 255) String userId) { }

    @GetMapping("/workspace")
    public ApiResponse<?> current() {
        var user = users.administratorWorkspace();
        return ApiResponse.ok(Map.of("userId", user.id(), "name", user.name(), "devices", devices.listForUser(user.id())));
    }

    @PostMapping("/workspace/claim")
    public ApiResponse<?> claim(@Valid @RequestBody Claim request) {
        return ApiResponse.ok(workspace.claim(request.claimCode(), request.name()));
    }

    @PostMapping("/devices/{deviceId}/assignment")
    public ApiResponse<?> assign(@PathVariable String deviceId, @Valid @RequestBody Assignment request) {
        return ApiResponse.ok(workspace.assign(deviceId, request.userId()));
    }
}
