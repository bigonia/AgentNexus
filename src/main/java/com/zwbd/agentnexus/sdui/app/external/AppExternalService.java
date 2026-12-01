package com.zwbd.agentnexus.sdui.app.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import com.zwbd.agentnexus.sdui.app.artifact.AppArtifactService;
import com.zwbd.agentnexus.sdui.app.definition.AppDefinitionStore;
import com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore;
import com.zwbd.agentnexus.sdui.app.runtime.AppRunStore;
import com.zwbd.agentnexus.sdui.app.runtime.AppRuntimeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

@Service
@RequiredArgsConstructor
public class AppExternalService {
    private final AppExternalStore store;
    private final AppInstallationStore installations;
    private final AppDefinitionStore definitions;
    private final AppRuntimeService runtime;
    private final AppRunStore runs;
    private final AppArtifactService artifacts;
    private final ObjectMapper mapper;
    private final SecureRandom random = new SecureRandom();
    private static final int MAX_INPUT_BYTES = 262144;
    private static final int MAX_AUDIO_BYTES = 2 * 1024 * 1024;
    private static final Map<String, Object> ID = Map.of("type", "string", "minLength", 1, "maxLength", 128);

    public List<Map<String, Object>> tools(boolean readOnly) {
        if (readOnly) return List.of(tool("app_external_grants", "查询统一安装的外部凭据范围与有效期，不返回秘密。",
                object(Map.of("installationId", ID), "installationId"), true));
        return List.of(
                tool("app_external_grant", "为冻结安装的具名 external 入口签发限时凭据，credential 只返回一次；allowArtifacts 显式授权音频文件上传和结果读取。",
                        object(Map.of("installationId", ID, "revision", Map.of("type", "integer", "minimum", 1),
                                "entries", Map.of("type", "array", "items", ID, "minItems", 1, "maxItems", 64),
                                "days", Map.of("type", "integer", "minimum", 1, "maximum", 365), "allowArtifacts", Map.of("type", "boolean")),
                                "installationId", "revision", "entries", "days"), false),
                tool("app_external_revoke", "撤销统一安装的外部凭据；已发生的效果不回滚，排队和续接步骤重新校验凭据。",
                        object(Map.of("installationId", ID, "grantId", ID), "installationId", "grantId"), false));
    }

    public Object execute(String name, Map<String, Object> args) {
        String id = (String) args.get("installationId");
        var installation = installations.get(GlobalContext.getUserId(), id);
        return switch (name) {
            case "app_external_grants" -> store.list(GlobalContext.getUserId(), id);
            case "app_external_revoke" -> {
                store.revoke(GlobalContext.getUserId(), id, (String) args.get("grantId"));
                yield Map.of("ok", true, "revoked", true);
            }
            case "app_external_grant" -> {
                @SuppressWarnings("unchecked") var entries = (List<String>) args.get("entries");
                yield issue(installation, ((Number) args.get("revision")).intValue(), entries,
                        ((Number) args.get("days")).intValue(), Boolean.TRUE.equals(args.get("allowArtifacts")));
            }
            default -> throw new IllegalArgumentException("未知外部凭据操作");
        };
    }

    private Object issue(AppInstallationStore.Installation installation, int revision, List<String> entries, int days, boolean files) {
        if (!installation.enabled() || !"installed".equals(installation.status())) throw new OperationFailure("installation_inactive", 409, "安装未启用", null);
        if (revision != installation.revision()) throw new OperationFailure("revision_conflict", 409, "凭据必须绑定安装冻结修订", null);
        if (days < 1 || days > 365 || entries == null || entries.isEmpty() || entries.size() > 64 || entries.stream().distinct().count() != entries.size())
            throw new OperationFailure("invalid_scope", 400, "有效期1至365天，入口必须非空且不重复", null);
        JsonNode definition = definitions.get(installation.appId(), revision).definition();
        if (entries.stream().anyMatch(entry -> !"external".equals(definition.path("entries").path(entry).path("type").asText())))
            throw new OperationFailure("entry_not_exported", 403, "只能授权已声明的 external 入口名", null);
        byte[] secret = new byte[32]; random.nextBytes(secret);
        String credential = "apx_" + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        String grantId = UUID.randomUUID().toString();
        Instant expires = Instant.now().plusSeconds(days * 86400L);
        store.insert(grantId, GlobalContext.getUserId(), installation.id(), revision, hash(credential), mapper.valueToTree(entries), files, expires);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("grantId", grantId); result.put("installationId", installation.id()); result.put("revision", revision);
        result.put("entries", entries); result.put("allowArtifacts", files); result.put("credential", credential);
        result.put("credentialReturnedOnce", true); result.put("expiresAt", expires.toString());
        result.put("invokePath", "/api/v1/sdui/apps/" + installation.id() + "/entries/{entry}/invoke");
        result.put("queryPath", "/api/v1/sdui/apps/" + installation.id() + "/runs/{runId}/query");
        return result;
    }

    public Object invoke(String id, String entry, String credential, String requestId, Integer revision, JsonNode input) {
        var grant = resolve(id, credential);
        if (!allows(grant, entry)) throw new OperationFailure("entry_forbidden", 403, "凭据未授权此入口", null);
        if (revision == null || revision != grant.revision()) throw new OperationFailure("revision_conflict", 409, "expectedRevision 必须为凭据绑定的安装修订", null);
        if (requestId == null || requestId.isBlank() || requestId.length() > 128 || input == null || !input.isObject()
                || input.toString().getBytes(StandardCharsets.UTF_8).length > MAX_INPUT_BYTES)
            throw new OperationFailure("invalid_input", 400, "requestId 为1至128字符，input 为不超过256KiB的对象", null);
        return asOwner(grant.owner(), () -> {
            var previous = store.previous(grant, requestId, entry, input);
            if (previous != null) return runtime.execute("app_run", Map.of("runId", previous.runId()));
            visitAudio(input, value -> requireArtifact(grant, value.path("artifactId").asText()));
            var plan = runtime.externalPlan(id, entry, input);
            var reservation = store.reserve(grant, requestId, entry, input, plan.operation(), plan.input());
            if (reservation.created()) runtime.enqueuePrepared(grant.owner(), reservation.runId());
            return runtime.execute("app_run", Map.of("runId", reservation.runId()));
        });
    }

    public Object query(String id, String runId, String credential) {
        var grant = resolve(id, credential);
        return asOwner(grant.owner(), () -> {
            var run = runs.get(grant.owner(), runId);
            var context = runs.context(grant.owner(), runId);
            if (!id.equals(run.installationId()) || !grant.id().equals(context.path("externalGrantId").asText())
                    || !allows(grant, context.path("externalEntry").asText()))
                throw new OperationFailure("not_found", 404, "运行不属于此凭据", null);
            if (grant.artifacts() && run.result() != null) visitAudio(run.result(), value -> store.linkArtifact(grant.id(), value.path("artifactId").asText()));
            return runtime.execute("app_run", Map.of("runId", runId));
        });
    }

    public Object upload(String id, String credential, String base64) {
        var grant = resolve(id, credential);
        if (!grant.artifacts()) throw new OperationFailure("artifact_forbidden", 403, "凭据未授权文件", null);
        if (base64 == null || base64.length() > ((MAX_AUDIO_BYTES + 2) / 3) * 4) throw new OperationFailure("invalid_audio", 400, "音频最多2MiB", null);
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(base64); }
        catch (IllegalArgumentException error) { throw new OperationFailure("invalid_audio", 400, "base64 无效", null); }
        if (bytes.length == 0 || bytes.length > MAX_AUDIO_BYTES || bytes.length % 2 != 0)
            throw new OperationFailure("invalid_audio", 400, "音频须为非空22050Hz单声道16bit PCM", null);
        var result = artifacts.upload(grant.owner(), "audio", "audio/pcm;rate=22050;channels=1;bits=16", bytes);
        String artifactId = (String) result.get("artifactId");
        store.linkArtifact(grant.id(), artifactId);
        return Map.of("artifactId", artifactId, "type", "audio");
    }

    public byte[] content(String id, String artifactId, String credential) {
        var grant = resolve(id, credential);
        requireArtifact(grant, artifactId);
        return artifacts.content(grant.owner(), artifactId);
    }

    private void requireArtifact(AppExternalStore.Grant grant, String artifactId) {
        if (!grant.artifacts() || !store.allowsArtifact(grant.id(), artifactId))
            throw new OperationFailure("artifact_forbidden", 403, "文件不在此凭据的授权范围", null);
        artifacts.requireTypedReference(grant.owner(), mapper.valueToTree(Map.of("artifactId", artifactId, "type", "audio")), "audio");
    }

    public static void visitAudio(JsonNode value, java.util.function.Consumer<JsonNode> action) {
        if (value.isObject() && value.path("type").asText().equals("audio") && value.has("artifactId")) { action.accept(value); return; }
        if (value.isContainerNode()) value.forEach(child -> visitAudio(child, action));
    }

    private AppExternalStore.Grant resolve(String id, String secret) {
        if (secret == null || !secret.matches("apx_[A-Za-z0-9_-]{43}")) throw new OperationFailure("invalid_credential", 401, "外部凭据无效", null);
        return store.resolve(id, hash(secret));
    }

    private boolean allows(AppExternalStore.Grant grant, String entry) {
        for (JsonNode name : grant.entries()) if (entry.equals(name.asText())) return true;
        return false;
    }

    private <T> T asOwner(String owner, Supplier<T> action) {
        Object prior = GlobalContext.get(GlobalContext.KEY_USER_ID);
        GlobalContext.set(GlobalContext.KEY_USER_ID, owner);
        try { return action.get(); }
        finally { GlobalContext.set(GlobalContext.KEY_USER_ID, prior); }
    }

    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException error) { throw new IllegalStateException(error); }
    }

    private static Map<String, Object> object(Map<String, Object> fields, String... required) {
        return Map.of("type", "object", "properties", fields, "required", List.of(required), "additionalProperties", false);
    }
    private static Map<String, Object> tool(String name, String description, Map<String, Object> schema, boolean readOnly) {
        return Map.of("name", name, "description", description, "inputSchema", schema, "outputSchema", AgentToolTransport.outputSchema(),
                "annotations", Map.of("readOnlyHint", readOnly, "destructiveHint", !readOnly, "openWorldHint", false));
    }
}
