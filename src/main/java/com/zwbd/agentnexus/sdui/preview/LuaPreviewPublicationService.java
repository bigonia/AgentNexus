package com.zwbd.agentnexus.sdui.preview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;

/** Durable publication evidence is independent of the 24h preview/image TTL. */
@Service
@RequiredArgsConstructor
public class LuaPreviewPublicationService {
    private final LuaPreviewStore store;
    private final LuaAuthoringContextService contexts;
    private final ResourceCatalogService resources;
    private final ObjectMapper mapper;

    @Transactional
    public ObjectNode save(String title, List<String> ids, boolean acceptApproximate, List<String> acceptRemoved) {
        if (title == null || title.isBlank() || title.length() > 200 || ids == null || ids.isEmpty() || ids.size() > 8)
            throw new LuaPreviewException("preview_required: 请提供标题与1–8个预览凭据");
        var records = ids.stream().map(id -> store.get(id, "preview")).toList();
        JsonNode first = records.get(0);
        store.get(first.path("contextId").asText(), "context"); // Context TTL and tenant identity must still be valid.
        var covered = new HashSet<String>();
        for (var record : records) {
            for (String key : List.of("sourceSha256", "contextId", "profileSha256", "workerImage", "deviceId", "baseline")) {
                if (!record.path(key).equals(first.path(key))) throw new LuaPreviewException("preview_mismatch: 不同源码、上下文或profile不能混用");
            }
            if (!record.path("publishable").asBoolean()) throw new LuaPreviewException("preview_blocked: 仍有失败样例或文字诊断");
            record.path("cases").forEach(c -> covered.add(c.path("sectionType").asText()));
        }
        if (!acceptApproximate) throw new LuaPreviewException("approximate_acceptance_required: 保存前需接受近似profile差异");
        var declared = new HashSet<String>();
        first.path("manifest").path("sections").forEach(section -> declared.add(section.path("type").asText()));
        if (!covered.containsAll(declared)) throw new LuaPreviewException("preview_coverage_missing: 请为完整模块中的每个页面提供成功样例");
        assertFresh(first, null);
        var removed = new HashSet<String>();
        first.path("baseline").path("pages").forEach(p -> {
            if (!declared.contains(p.path("type").asText())) removed.add(p.path("type").asText());
        });
        if (!new HashSet<>(acceptRemoved).containsAll(removed))
            throw new LuaPreviewException("module_removal_requires_acceptance: 将删除页面 " + removed + "，请显式传acceptRemovedSections");
        String source = first.path("source").asText();
        byte[] encoded = SdrResourceCodec.encodeLua(source.getBytes(StandardCharsets.UTF_8));
        String hash = SdrResourceCodec.validate(encoded, null).sha256();
        var existing = resources.list().stream().filter(r -> hash.equals(r.sha256())).findFirst();
        ResourceCatalogService.ResourceDetail resource;
        if (existing.isPresent()) resource = new ResourceCatalogService.ResourceDetail(existing.get());
        else {
            try { resource = resources.create("lua_ui", title, null, List.of(), new ByteArrayInputStream(encoded)); }
            catch (java.io.IOException error) { throw new IllegalStateException("页面源码保存失败", error); }
        }
        var evidence = (ObjectNode)first.deepCopy();
        evidence.remove(List.of("source", "inputs", "cases", "expiresAt"));
        evidence.put("resourceSha256", hash); evidence.put("acceptedAt", Instant.now().toString());
        evidence.put("acceptApproximate", true); evidence.set("previewIds", mapper.valueToTree(ids));
        evidence.set("removedSections", mapper.valueToTree(removed));
        store.provenance(resource.resource().id(), first.path("deviceId").asText(), evidence);
        var result = mapper.createObjectNode().put("ok", true);
        result.set("resource", mapper.valueToTree(resource.resource())); result.set("verification", evidence);
        return result;
    }

    public JsonNode assertDeployable(String device, String resourceId) {
        var evidence = store.provenance(resourceId, device);
        var resource = resources.find(resourceId).orElseThrow(() -> new IllegalArgumentException("页面模块不存在"));
        if (!resource.resource().sha256().equals(evidence.path("resourceSha256").asText())) throw new LuaPreviewException("preview_stale: 资源身份变化");
        assertFresh(evidence, resource.resource().sha256());
        return evidence;
    }

    public void assertSelectable(String device, String hash) {
        var resource = resources.list().stream().filter(r -> hash.equals(r.sha256())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("页面模块不存在"));
        assertDeployable(device, resource.id());
    }

    public void assertObserved(JsonNode evidence, JsonNode state, String target) {
        if (evidence != null && "historical_recovery".equals(evidence.path("kind").asText())) return;
        if (evidence == null) throw new LuaPreviewException("preview_required: 部署缺少冻结的验证来源，请重新预览并创建部署");
        if (!evidence.path("workerImage").asText().equals(contexts.workerImage())) throw new LuaPreviewException("preview_stale: 隔离渲染包已更新，请重新预览");
        if (!contexts.profileHash().equals(evidence.path("profileSha256").asText())) throw new LuaPreviewException("preview_stale: profile已变化");
        String boot = state.path("boot_sha256").asText("");
        if ("native".equals(state.path("state").asText())) boot = "";
        if (!boot.equals(evidence.path("baseline").path("moduleSha256").asText()) && !boot.equals(target))
            throw new LuaPreviewException("module_baseline_changed: 终端实际启动模块与预览基线不同，请合并新模块后重新预览");
    }

    private void assertFresh(JsonNode evidence, String target) {
        if (!evidence.path("workerImage").asText().equals(contexts.workerImage())) throw new LuaPreviewException("preview_stale: 隔离渲染包已更新，请重新预览");
        if (!contexts.profileHash().equals(evidence.path("profileSha256").asText())) throw new LuaPreviewException("preview_stale: 平台profile变化，请重新预览");
        var current = contexts.snapshot(evidence.path("deviceId").asText(), false);
        String actual = current.path("moduleSha256").asText();
        if (!actual.equals(evidence.path("baseline").path("moduleSha256").asText()) && !actual.equals(target))
            throw new LuaPreviewException("module_baseline_changed: 原模块已变化，请获取新上下文并合并后重新预览");
    }
}
