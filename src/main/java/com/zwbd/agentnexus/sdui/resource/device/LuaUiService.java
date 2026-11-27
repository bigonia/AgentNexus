package com.zwbd.agentnexus.sdui.resource.device;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;

/** Lua selection persists the next boot configuration; reboot stays an explicit product action. */
@Service
@RequiredArgsConstructor
public class LuaUiService {
    private final DeviceResourceService resources;
    private final SdCommandService commands;
    private final DeviceUiExecutor executor;

    public record Receipt(String requestId, boolean accepted, boolean confirmed, String error,
                          JsonNode state, JsonNode storage, boolean configuredResourceLoaded) {}

    public Receipt select(String deviceId, String sha256) {
        resources.assertOwnedDevice(deviceId);
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("无效资源 hash");
        return executor.execute(deviceId, () -> {
            var snapshot = resources.snapshot(deviceId);
            if (!snapshot.snapshotValid() || snapshot.items().stream().noneMatch(item -> sha256.equals(item.sha256())
                    && "lua_ui".equals(item.type()) && item.recognized() && !item.metadataMismatch()))
                throw new IllegalArgumentException("请先上传并刷新终端 Lua 资源清单");
            var storage = queryStorage(deviceId);
            if (!storage.completed() || !"ready".equals(storage.event().path("state").asText()))
                throw new IllegalArgumentException("SD 存储尚未就绪");
            var result = commands.execute(deviceId, V2Names.DISPLAY_LUA_SELECT, Map.of("sha256", sha256),
                    V2Names.DISPLAY_LUA_RESULT, null, 15_000, storage.connectionGeneration()).join();
            return selected(result, sha256);
        });
    }

    public Receipt disable(String deviceId) {
        resources.assertOwnedDevice(deviceId);
        return executor.execute(deviceId, () -> selected(commands.execute(deviceId, V2Names.DISPLAY_LUA_DISABLE,
                null, V2Names.DISPLAY_LUA_RESULT, null, 15_000).join(), null));
    }

    public Receipt status(String deviceId) {
        resources.assertOwnedDevice(deviceId);
        return executor.execute(deviceId, () -> {
            var result = commands.execute(deviceId, V2Names.DISPLAY_LUA_STATUS, null,
                    V2Names.DISPLAY_LUA_STATE, null, 10_000).join();
            if (!result.completed()) return new Receipt(result.requestId(), result.resultOk(), false,
                    result.error(), result.event(), null, false);
            var storage = commands.execute(deviceId, V2Names.STORAGE_STATUS_GET, null,
                    V2Names.STORAGE_STATUS_EVENT, null, 10_000, result.connectionGeneration()).join();
            JsonNode state = result.event();
            String configured = state.path("configured_sha256").asText("");
            boolean loaded = state.path("api_version").asInt(-1) == 2 && storage.completed() && "ready".equals(storage.event().path("state").asText())
                    && "resource".equals(state.path("configured").asText()) && configured.matches("[0-9a-f]{64}")
                    && configured.equals(state.path("boot_sha256").asText()) && state.path("boot_complete").isBoolean() && state.path("boot_complete").asBoolean(false)
                    && "loaded".equals(state.path("state").asText()) && state.path("restart_required").isBoolean()
                    && !state.path("restart_required").asBoolean(true);
            return new Receipt(result.requestId(), true, true, null, state, storage.event(), loaded);
        });
    }

    private SdCommandService.CommandOutcome queryStorage(String deviceId) {
        return commands.execute(deviceId, V2Names.STORAGE_STATUS_GET, null,
                V2Names.STORAGE_STATUS_EVENT, null, 10_000).join();
    }

    private static Receipt selected(SdCommandService.CommandOutcome result, String expectedHash) {
        boolean selected = result.completed() && "selected".equals(result.event().path("state").asText())
                && (expectedHash == null ? result.event().path("sha256").isNull()
                        : expectedHash.equals(result.event().path("sha256").asText()));
        String error = result.error() != null ? result.error() : result.event() != null
                && !selected ? result.event().path("error").asText("lua_selection_failed") : null;
        return new Receipt(result.requestId(), result.resultOk(), selected, error, result.event(), null, false);
    }
}
