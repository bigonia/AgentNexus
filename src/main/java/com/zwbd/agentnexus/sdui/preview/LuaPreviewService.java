package com.zwbd.agentnexus.sdui.preview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;

@Service
@RequiredArgsConstructor
public class LuaPreviewService {
    private final LuaAuthoringContextService contexts;
    private final LuaPreviewStore store;
    private final LuaPreviewWorker worker;
    private final ObjectMapper mapper;
    private final LuaModuleImpactService impacts;
    @org.springframework.beans.factory.annotation.Value("${sdui.lua-preview.preview-base-url:}") private String previewBaseUrl;

    public ObjectNode preview(String contextId, String source, JsonNode cases, boolean approximate) {
        SdrResourceCodec.encodeLua(source.getBytes(StandardCharsets.UTF_8));
        var context = store.get(contextId, "context");
        var current = contexts.snapshot(context.path("deviceId").asText());
        if (!current.path("moduleSha256").equals(context.path("baseline").path("moduleSha256")))
            throw new LuaPreviewException("module_baseline_changed: 原模块已变化，请重新获取上下文并合并源码");
        if (!context.path("workerImage").asText().equals(worker.identity())) throw new LuaPreviewException("preview_stale: 渲染包已更新，请重新获取上下文");
        if (!context.path("profileSha256").asText().equals(contexts.profileHash())) throw new LuaPreviewException("preview_stale: profile已更新");
        if (!approximate) throw new LuaPreviewException("approximate_preview_requires_opt_in: 此设备身份未完全匹配，请显式允许近似预览");
        JsonNode manifest = manifest(source);
        var declared = new HashSet<String>();
        manifest.path("sections").forEach(s -> declared.add(s.path("type").asText()));
        if (!cases.isArray() || cases.size() < 1 || cases.size() > 4) throw new LuaPreviewException("invalid_cases: 每次1–4个样例");
        var ids = new HashSet<String>();
        for (var sample : cases) {
            String id = sample.path("id").asText();
            if (!id.matches("[A-Za-z0-9_-]{1,64}") || !ids.add(id) || !declared.contains(sample.path("sectionType").asText())
                    || !sample.path("fields").isObject() || sample.path("fields").has("type"))
                throw new LuaPreviewException("invalid_cases: 样例id需唯一、类型需已声明，fields不能覆盖type");
        }
        var request = mapper.createObjectNode().put("source", source);
        request.set("cases", cases);
        var rendered = worker.render(GlobalContext.getUserId(), request);
        if (!rendered.path("sourceSha256").asText().equals(LuaAuthoringContextService.hash(source))
                || !rendered.path("profileSha256").asText().equals(contexts.profileHash())
                || rendered.path("protocolVersion").asInt() != 1 || rendered.path("cases").size() != cases.size())
            throw new LuaPreviewException("preview_profile_mismatch: Worker包与平台契约不同");
        var record = mapper.createObjectNode();
        record.put("contextId", contextId); record.put("source", source);
        record.put("sourceSha256", rendered.path("sourceSha256").asText());
        record.put("workerImage", worker.identity());
        record.put("profileSha256", contexts.profileHash()); record.put("deviceId", context.path("deviceId").asText());
        record.put("fidelity", "approximate"); record.set("differences", contexts.profile().path("differences"));
        record.set("baseline", context.path("baseline")); record.set("manifest", manifest); record.set("inputs", cases.deepCopy());
        record.put("expiresAt", Instant.now().plusSeconds(86400).toString());
        var results = record.putArray("cases");
        var images = new ArrayList<byte[]>();
        boolean publishable = true;
        for (var sample : rendered.path("cases")) {
            ObjectNode value = (ObjectNode)sample.deepCopy();
            publishable &= value.path("publishable").asBoolean(false);
            if (value.has("png")) {
                byte[] png = Base64.getDecoder().decode(value.remove("png").asText());
                if (png.length > 524288) throw new LuaPreviewException("preview_image_limit");
                value.put("imageIndex", images.size()); images.add(png);
            }
            results.add(value);
        }
        record.put("publishable", publishable);
        record.set("impact", impacts.describe(context.path("deviceId").asText(), context.path("baseline"), manifest));
        String id = store.save("preview", record, images);
        var response = visible(id, record);
        var encoded = response.putObject("detail").putArray("previewPng");
        images.forEach(png -> encoded.add(Base64.getEncoder().encodeToString(png)));
        response.put("ok", true); return response;
    }

    public ObjectNode get(String id) { return visible(id, store.get(id, "preview")); }

    private ObjectNode visible(String id, JsonNode record) {
        var result = (ObjectNode)record.deepCopy();
        result.remove(List.of("source", "inputs"));
        result.put("previewId", id); result.put("previewUrl", previewBaseUrl.replaceAll("/+$", "") + "/lua-previews/" + id); result.put("ok", true);
        result.put("nextAction", result.path("publishable").asBoolean()
                ? "检查图片；全部页面样例通过后使用previewIds保存完整模块，不自动部署或重启"
                : "根据cases诊断修改完整源码并重新预览；失败样例不能用于发布");
        return result;
    }

    public JsonNode manifest(String source) {
        String prefix = "--[=[SDUI_SECTION_V1\n";
        int end = source.indexOf("\n]=]", prefix.length());
        if (!source.startsWith(prefix) || end < 0) throw new LuaPreviewException("invalid_manifest: 缺少文件头声明");
        try {
            JsonNode value = mapper.readTree(source.substring(prefix.length(), end));
            if (!value.path("sections").isArray() || value.path("sections").isEmpty() || value.path("sections").size() > 8)
                throw new LuaPreviewException("invalid_manifest");
            return value;
        } catch (java.io.IOException error) { throw new LuaPreviewException("invalid_manifest", error); }
    }
}
