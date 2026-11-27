package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.resource.device.LuaUiService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/sdui/devices/{deviceId}/lua-ui")
@RequiredArgsConstructor
public class LuaUiController {
    private final LuaUiService lua;

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public ApiResponse<Void> rejected(RuntimeException error) {
        // Serialized device work wraps admission errors in ExecutionException.
        Throwable reason = error;
        while (reason.getCause() != null && reason.getCause() != reason) reason = reason.getCause();
        String message = reason instanceof IllegalArgumentException || reason instanceof IllegalStateException
                ? reason.getMessage() : "Lua 操作未完成，请检查设备连接、SD 状态和资源清单";
        return ApiResponse.error(40900, message);
    }

    @GetMapping
    public ApiResponse<LuaUiService.Receipt> status(@PathVariable String deviceId) {
        return ApiResponse.ok(lua.status(deviceId));
    }
    @PostMapping("/disable")
    public ApiResponse<LuaUiService.Receipt> disable(@PathVariable String deviceId) {
        return ApiResponse.ok(lua.disable(deviceId));
    }
}
