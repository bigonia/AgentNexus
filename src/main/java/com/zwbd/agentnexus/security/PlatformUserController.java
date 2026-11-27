package com.zwbd.agentnexus.security;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.service.SduiDeviceService;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin/users")
@RequiredArgsConstructor
public class PlatformUserController {
    private final PlatformUserService users;
    private final AgentTokenService tokens;
    private final AgentDeviceService devices;
    private final SduiDeviceService deviceManagement;
    private final PlatformUserLifecycleService lifecycle;

    public record CreateUser(@NotBlank @Size(max = 100) String name) { }
    public record UpdateUser(@Size(min = 1, max = 100) String name, Boolean enabled) { }
    public record ClaimDevice(@NotBlank @Size(min = 6, max = 6) String claimCode, @Size(max = 100) String name) { }

    @GetMapping
    public ApiResponse<List<PlatformUserService.UserView>> list() { return ApiResponse.ok(users.list()); }

    @PostMapping
    public ApiResponse<Map<String, Object>> create(@Valid @RequestBody CreateUser request) {
        return ApiResponse.ok(lifecycle.create(request.name()));
    }

    @PatchMapping("/{userId}")
    public ApiResponse<PlatformUserService.UserView> update(@PathVariable String userId, @Valid @RequestBody UpdateUser request) {
        if (request.name() == null && request.enabled() == null) throw new IllegalArgumentException("请提供名称或启用状态");
        return ApiResponse.ok(users.update(userId, request.name(), request.enabled()));
    }

    @GetMapping("/{userId}/devices")
    public ApiResponse<List<Map<String, Object>>> devices(@PathVariable String userId) {
        users.require(userId);
        return ApiResponse.ok(devices.listForUser(userId));
    }

    @DeleteMapping("/{userId}")
    public ApiResponse<Map<String, Object>> close(@PathVariable String userId) {
        return ApiResponse.ok(lifecycle.close(userId));
    }

    @GetMapping("/{userId}/token")
    public ApiResponse<Map<String, Object>> token(@PathVariable String userId, jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        users.require(userId);
        return ApiResponse.ok(tokens.current(userId));
    }

    @PostMapping("/{userId}/devices/claim")
    public ApiResponse<?> claim(@PathVariable String userId, @Valid @RequestBody ClaimDevice request) {
        users.require(userId);
        String previous = GlobalContext.getUserId();
        GlobalContext.set(GlobalContext.KEY_USER_ID, userId);
        try { return ApiResponse.ok(deviceManagement.claimByCode(request.claimCode(), request.name())); }
        finally { GlobalContext.set(GlobalContext.KEY_USER_ID, previous); }
    }

    @DeleteMapping("/{userId}/devices/{deviceId}")
    public ApiResponse<?> release(@PathVariable String userId, @PathVariable String deviceId) {
        users.require(userId);
        if (devices.listForUser(userId).stream().noneMatch(device -> deviceId.equals(device.get("id"))))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "设备不属于该用户");
        deviceManagement.deleteDevice(deviceId);
        return ApiResponse.ok(Map.of("released", true, "physicalCleanupConfirmed", false));
    }

    @PostMapping("/{userId}/token/reset")
    public ApiResponse<Map<String, Object>> resetToken(@PathVariable String userId) {
        return ApiResponse.ok(tokens.reset(userId));
    }
}
