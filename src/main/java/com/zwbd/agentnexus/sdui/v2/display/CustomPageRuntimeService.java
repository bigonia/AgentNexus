package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.resource.catalog.CustomPageLibraryService;
import com.zwbd.agentnexus.common.web.GlobalContext;
import java.util.concurrent.atomic.AtomicLong;
import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaKind;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Runtime observations are tied to both connection generation and UI schema identity. */
@Service
@RequiredArgsConstructor
public class CustomPageRuntimeService {
    private final SdCommandService commands;
    private final DeviceConnectionRegistry connections;
    private final CapabilityRegistryV2 schemas;
    private final DeviceTenantScope tenants;
    private final CustomPageLibraryService library;
    private final Map<String, Observation> observations = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();
    private final Map<String, Long> latest = new ConcurrentHashMap<>();
    private record Observation(long querySequence, long generation, String schemaHash, JsonNode state) {}

    public CompletableFuture<JsonNode> refresh(String device) {
        var schema = schemas.rawSchemaFor(device, SchemaKind.UI).orElse(null);
        String hash = schema == null ? null : schema.hash();
        if (hash == null || !connections.isOnline(device)
                || !schemas.readinessOf(device).allowsBusiness()) return CompletableFuture.completedFuture(null);
        long requestSequence = sequence.incrementAndGet();
        latest.merge(device, requestSequence, Math::max);
        return commands.execute(device, V2Names.DISPLAY_LUA_STATUS, null,
                V2Names.DISPLAY_LUA_STATE, null, 10_000).thenApply(result -> {
            JsonNode state = result.event();
            boolean current = connections.find(device).map(c -> c.getGeneration() == result.connectionGeneration()).orElse(false)
                    && schemas.rawSchemaFor(device, SchemaKind.UI).map(s -> hash.equals(s.hash())).orElse(false);
            if (!current || !Long.valueOf(requestSequence).equals(latest.get(device))) return null;
            if (!result.completed() || state == null || !state.path("api_version").isIntegralNumber()
                    || state.path("api_version").asInt(-1) != 2 || !state.path("boot_complete").isBoolean()
                    || !state.path("boot_complete").asBoolean(false) || !state.path("custom_sections").isArray()
                    || ("loaded".equals(state.path("state").asText()) && !state.path("boot_sha256").asText().matches("[0-9a-f]{64}"))) {
                observations.compute(device, (key, previous) -> previous != null && previous.querySequence() > requestSequence
                        ? previous : new Observation(requestSequence, result.connectionGeneration(), hash, null));
                return null;
            }
            observations.compute(device, (key, previous) -> previous != null && previous.querySequence() > requestSequence
                    ? previous : new Observation(requestSequence, result.connectionGeneration(), hash, state.deepCopy()));
            if (!GlobalContext.DEFAULT_USER_ID.equals(tenants.ownerOf(device))) tenants.runWith(device, () ->
                    library.discover(device, state.path("boot_sha256").asText(), hash, schema.json().path("custom_sections")));
            return state;
        });
    }

    public JsonNode current(String device) {
        Observation value = observations.get(device);
        if (value == null || !connections.isOnline(device) || !schemas.readinessOf(device).allowsBusiness()
                || !connections.find(device).map(c -> c.getGeneration() == value.generation()).orElse(false)
                || !schemas.rawSchemaFor(device, SchemaKind.UI).map(s -> value.schemaHash().equals(s.hash())).orElse(false)) return null;
        return value.state();
    }

    public String state(String device, String type) {
        JsonNode value = current(device);
        if (value == null) return "unknown";
        if (!"loaded".equals(value.path("state").asText())) return "failed";
        for (JsonNode section : value.path("custom_sections")) {
            if (type.equals(section.path("type").asText())) return section.path("state").asText("unknown");
        }
        return "unavailable";
    }

    public String error(String device, String type) {
        JsonNode value = current(device);
        if (value == null) return "运行状态尚未确认";
        if (!"loaded".equals(value.path("state").asText())) return value.path("module_error").asText("模块不可用");
        for (JsonNode section : value.path("custom_sections")) {
            if (type.equals(section.path("type").asText())) return section.path("error").asText("");
        }
        return "当前模块未提供此页面";
    }

    @EventListener
    public void ready(DeviceRuntimeReadyEvent event) { refresh(event.deviceId()).exceptionally(error -> null); }
    @EventListener
    public void disconnected(DeviceDisconnectedEvent event) { observations.remove(event.deviceId()); latest.remove(event.deviceId()); }
    @EventListener
    public void replaced(DeviceConnectionTakenOverEvent event) { observations.remove(event.deviceId()); latest.remove(event.deviceId()); }
}
