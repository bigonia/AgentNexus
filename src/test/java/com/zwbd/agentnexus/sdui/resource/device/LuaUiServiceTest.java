package com.zwbd.agentnexus.sdui.resource.device;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LuaUiServiceTest {
    private static final String HASH = "a".repeat(64);
    private final ObjectMapper json = new ObjectMapper();
    private final SdCommandService commands = mock(SdCommandService.class);
    private final DeviceUiExecutor dispatcher = mock(DeviceUiExecutor.class);
    private final DeviceResourceService resources = mock(DeviceResourceService.class);
    private final LuaUiService lua = new LuaUiService(resources, commands, dispatcher);

    private LuaUiService.Receipt query(String bootHash, String state, boolean restart, String storage) {
        when(dispatcher.execute(eq("d"), any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(1)).get());
        ObjectNode snapshot = json.createObjectNode().put("api_version", 2).put("configured", "resource").put("configured_sha256", HASH)
                .put("boot_sha256", bootHash).put("state", state).put("boot_complete", true)
                .put("restart_required", restart);
        when(commands.execute(eq("d"), eq(V2Names.DISPLAY_LUA_STATUS), isNull(),
                eq(V2Names.DISPLAY_LUA_STATE), isNull(), anyLong()))
                .thenReturn(CompletableFuture.completedFuture(new SdCommandService.CommandOutcome("lua", 5, true, null, snapshot)));
        when(commands.execute(eq("d"), eq(V2Names.STORAGE_STATUS_GET), isNull(),
                eq(V2Names.STORAGE_STATUS_EVENT), isNull(), anyLong(), eq(5L)))
                .thenReturn(CompletableFuture.completedFuture(new SdCommandService.CommandOutcome("sd", 5, true, null,
                        json.createObjectNode().put("state", storage))));
        return lua.status("d");
    }

    @Test
    void confirmsOnlyTheConfiguredResourceLoadedOnTheCurrentBootWithReadyStorage() {
        assertTrue(query(HASH, "loaded", false, "ready").configuredResourceLoaded());
    }

    @Test
    void doesNotConfuseAnOldBootOrPendingRestartWithSuccessfulDeployment() {
        assertFalse(query("b".repeat(64), "loaded", false, "ready").configuredResourceLoaded());
        assertFalse(query(HASH, "loaded", true, "ready").configuredResourceLoaded());
    }

    @Test
    void reportsCurrentStateWithoutClaimingLoadedWhenRuntimeFailedOrStorageIsUnavailable() {
        assertFalse(query(HASH, "failed", false, "ready").configuredResourceLoaded());
        assertFalse(query(HASH, "loaded", false, "unavailable").configuredResourceLoaded());
    }
    @Test
    void aFailedSelectionWithoutAResourceHashStillReportsItsCorrelatedError() {
        when(dispatcher.execute(eq("d"), any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(1)).get());
        var inventory = mock(DeviceResourceService.DeviceResourcesView.class);
        when(inventory.snapshotValid()).thenReturn(true);
        when(inventory.items()).thenReturn(java.util.List.of(new DeviceResourceService.ObservedResourceView(HASH,
                "lua_ui", 128, true, "resource", "script", null, java.util.List.of(), java.util.Map.of(), false)));
        when(resources.snapshot("d")).thenReturn(inventory);
        when(commands.execute(eq("d"), eq(V2Names.STORAGE_STATUS_GET), isNull(), eq(V2Names.STORAGE_STATUS_EVENT),
                isNull(), anyLong())).thenReturn(CompletableFuture.completedFuture(
                new SdCommandService.CommandOutcome("storage", 5, true, null, json.createObjectNode().put("state", "ready"))));
        when(commands.execute(eq("d"), eq(V2Names.DISPLAY_LUA_SELECT), any(), eq(V2Names.DISPLAY_LUA_RESULT),
                isNull(), anyLong(), eq(5L))).thenReturn(CompletableFuture.completedFuture(
                new SdCommandService.CommandOutcome("select", 5, true, null,
                        json.createObjectNode().put("state", "failed").putNull("sha256").put("error", "invalid_resource"))));
        var result = lua.select("d", HASH);
        assertTrue(result.accepted());
        assertFalse(result.confirmed());
        assertEquals("invalid_resource", result.error());
    }

}
