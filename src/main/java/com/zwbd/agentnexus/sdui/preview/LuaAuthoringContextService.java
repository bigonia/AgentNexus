package com.zwbd.agentnexus.sdui.preview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.display.DevicePageCatalogService;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class LuaAuthoringContextService {
    private final CapabilityQueryService capabilities;
    private final DevicePageCatalogService pages;
    private final ResourceCatalogService resources;
    private final LuaPreviewStore store;
    private final LuaPreviewWorker worker;
    private final com.zwbd.agentnexus.sdui.v2.display.CustomPageRuntimeService runtime;
    private final com.zwbd.agentnexus.sdui.resource.catalog.CustomPageLibraryService library;
    private final ObjectMapper mapper;

    public ObjectNode create(String device, boolean includeSource) {
        var current = snapshot(device);
        var context = mapper.createObjectNode();
        context.put("deviceId", device); context.put("observedAt", Instant.now().toString());
        context.put("expiresAt", Instant.now().plusSeconds(86400).toString());
        context.set("baseline", current); context.set("profile", ((ObjectNode)profile()).without("inputs"));
        context.put("profileSha256", profileHash());
        context.put("workerImage", workerImage());
        context.put("previewConfigured", !workerImage().isBlank());
        context.set("limits", mapper.valueToTree(Map.of("sourceBytes",65536,"luaHeapBytes",262144,"instructions",100000,
                "objects",48,"textBytes",4096,"labelBytes",512,"sections",8,"casesPerRequest",4)));
        context.set("api", mapper.valueToTree(List.of("ui.size() -> width,height", "ui.background(color)",
                "ui.label(x,y,w,h,text,color,font) -> objectId; font=1/2/3 均14px，自动换行",
                "ui.box(x,y,w,h,color,radius) -> objectId", "颜色为0xRRGGBB；所有坐标、宽高需落在屏幕内",
                "Schema14终端增加 sdui.time()、sdui.on_time_tick(1000|60000,callback)、ui.set_text(objectId,text)；静态预览暂不支持时钟API，需终端验证", "仅 base/math/string/table；无 require/io/os/load；静态预览拒绝 ui.pulse 与 math.randomseed",
                "math.random 使用固定种子20261126；整包替换时保留原模块全部页面并分别提供样例")));
        context.put("example", "--[=[SDUI_SECTION_V1\n{\"extension_api\":1,\"sections\":[{\"type\":\"custom.status\",\"title\":\"状态\",\"fields\":[{\"name\":\"message\",\"kind\":\"string\",\"required\":true,\"max_bytes\":96}]}]}\n]=]\nreturn {sections={[\"custom.status\"]=function(body) ui.background(0x09121C) ui.label(4,4,120,120,body.message,0xFFFFFF,1) return true end}}");
        if (includeSource && !current.path("moduleSha256").asText().isBlank()) {
            var resource = resources.list().stream().filter(r -> current.path("moduleSha256").asText().equals(r.sha256())).findFirst()
                    .orElseThrow(() -> new LuaPreviewException("baseline_source_missing: 原模块源码不在当前用户资源库，无法安全修改整包"));
            try { context.put("moduleSource", resources.readLuaSource(resource.id())); }
            catch (java.io.IOException error) { throw new LuaPreviewException("baseline_source_unavailable", error); }
            context.put("resourceId", resource.id());
        }
        String id = store.save("context", context, List.of());
        context.put("contextId", id); context.put("ok", true);
        return context;
    }

    /** Cached editing observation: ownership checked, no device command is sent. */
    public ObjectNode snapshot(String device) { return snapshot(device, true); }

    public ObjectNode snapshot(String device, boolean requireStable) {
        if (capabilities.device(device).isEmpty()) throw new IllegalArgumentException("设备不存在或无权访问");
        var schema = capabilities.knownSchemaOf(device).orElseThrow(() -> new LuaPreviewException("profile_unavailable: 尚无设备屏幕契约"));
        var screen = schema.surface() == null ? null : schema.surface().screen();
        if (screen == null || screen.width() != 128 || screen.height() != 128)
            throw new LuaPreviewException("profile_unavailable: 首期仅支持128×128屏幕");
        var catalog = pages.describe(device);
        var result = mapper.createObjectNode();
        result.put("uiSchemaHash", catalog.uiSchemaHash() == null ? "" : catalog.uiSchemaHash());
        result.put("observation", catalog.observation());
        result.put("board", schema.board() == null ? "unknown" : schema.board());
        result.set("pages", mapper.valueToTree(catalog.pages().stream().filter(p -> "custom".equals(p.source())).toList()));
        // A separate device-module projection also exists when the manifest is empty or failed.
        result.put("moduleSha256", baselineModule(device, catalog, requireStable));
        return result;
    }

    private String baselineModule(String device, DevicePageCatalogService.Catalog catalog, boolean requireStable) {
        var status = runtime.current(device);
        if (status != null) {
            String boot = status.path("boot_sha256").asText("");
            String configured = status.path("configured_sha256").asText("");
            if (requireStable && (status.path("restart_required").asBoolean() || (!configured.isBlank() && !configured.equals(boot))))
                throw new LuaPreviewException("module_baseline_unknown: 设备存在待生效配置，请先完成或撤销已有部署");
            if ("native".equals(status.path("state").asText())) return "";
            if (boot.matches("[a-f0-9]{64}")) return boot;
            throw new LuaPreviewException("module_baseline_unknown: 无法确认原模块身份");
        }
        String known = catalog.uiSchemaHash() == null ? null : library.moduleFor(device, catalog.uiSchemaHash());
        if (known != null) return known;
        if (catalog.pages().stream().anyMatch(p -> "custom".equals(p.source())))
            throw new LuaPreviewException("module_baseline_unknown: 原自定义模块身份缺失，请先刷新设备页面状态");
        return "";
    }

    public String workerImage() { return worker.identity(); }

    public JsonNode profile() {
        try (var input = new ClassPathResource("sdui/lua-preview/profile.json").getInputStream()) { return mapper.readTree(input); }
        catch (java.io.IOException error) { throw new LuaPreviewException("profile_unavailable", error); }
    }
    public String profileHash() {
        try (var input = new ClassPathResource("sdui/lua-preview/profile.json").getInputStream()) { return hash(input.readAllBytes()); }
        catch (java.io.IOException error) { throw new LuaPreviewException("profile_unavailable", error); }
    }
    public static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
    public static String hash(String value) { return hash(value.getBytes(StandardCharsets.UTF_8)); }
}
