package com.zwbd.agentnexus.sdui.app.artifact;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;

/** 统一业务的产物元数据、文件字节与引用保留：上传/读取/归属校验/引用保留/回收。文件路径不进业务定义。 */
@Service
@RequiredArgsConstructor
public class AppArtifactService {
    private final AppArtifactStore store;
    private final AppArtifactFiles files;

    private static final Duration DEFAULT_TTL = Duration.ofDays(7);

    public Map<String, Object> register(String userId, String kind, String mime, long size, String hash) {
        return register(userId, kind, mime, size, hash, DEFAULT_TTL);
    }

    public Map<String, Object> register(String userId, String kind, String mime, long size, String hash, Duration ttl) {
        requireIdentity(kind, mime, hash);
        var existing = store.findByHash(userId, hash);
        if (existing.isPresent()) {
            if (!kind.equals(existing.get().kind()) || !mime.equals(existing.get().mime()))
                throw new OperationFailure("artifact_format_conflict", 409, "相同字节已登记为其他产物格式", null);
            store.refreshExpiry(userId, existing.get().id(), Instant.now().plus(DEFAULT_TTL));
            return Map.of("artifactId", existing.get().id(), "reused", true, "kind", kind);
        }
        var saved = store.insert(userId, kind, mime, size, hash, Instant.now().plus(ttl));
        return Map.of("artifactId", saved.id(), "reused", false, "kind", kind);
    }

    /** 上传文件字节：按内容 sha256 去重落盘并登记元数据。 */
    public Map<String, Object> upload(String userId, String kind, String mime, byte[] bytes) {
        requireKindMime(kind, mime);
        if (bytes == null || bytes.length == 0) throw new OperationFailure("invalid_artifact", 400, "产物字节不能为空", null);
        String hash = sha256(bytes);
        var existing = store.findByHash(userId, hash);
        if (existing.isPresent()) {
            if (!kind.equals(existing.get().kind()) || !mime.equals(existing.get().mime()))
                throw new OperationFailure("artifact_format_conflict", 409, "相同字节已登记为其他产物格式", null);
            store.refreshExpiry(userId, existing.get().id(), Instant.now().plus(DEFAULT_TTL));
            return Map.of("artifactId", existing.get().id(), "reused", true, "kind", kind);
        }
        files.write(hash, bytes);
        var saved = store.insert(userId, kind, mime, bytes.length, hash, Instant.now().plus(DEFAULT_TTL));
        return Map.of("artifactId", saved.id(), "reused", false, "kind", kind, "size", bytes.length, "hash", hash);
    }

    public Map<String, Object> uploadFile(String userId, String kind, String mime, java.nio.file.Path source) {
        requireKindMime(kind, mime);
        try {
            long size = java.nio.file.Files.size(source);
            if (size == 0) throw new OperationFailure("invalid_artifact", 400, "产物文件不能为空", null);
            String hash = filesHash(source);
            files.write(hash, source);
            return register(userId, kind, mime, size, hash);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("产物文件不可用", e);
        }
    }

    public static String filesHash(java.nio.file.Path source) throws java.io.IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var input = java.nio.file.Files.newInputStream(source)) {
                byte[] buffer = new byte[64 * 1024];
                int length;
                while ((length = input.read(buffer)) != -1) digest.update(buffer, 0, length);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** 读取产物字节（归属校验）。 */
    public byte[] content(String userId, String artifactId) {
        var artifact = store.get(userId, artifactId);
        return files.read(artifact.hash());
    }

    public Map<String, Object> get(String userId, String artifactId) {
        var artifact = store.get(userId, artifactId);
        return Map.of("artifactId", artifact.id(), "kind", artifact.kind(), "mime", artifact.mime(),
                "size", artifact.size(), "hash", artifact.hash(), "status", artifact.status(), "expiresAt", artifact.expiresAt().toString());
    }

    /** 声明持有引用，供运行、检查点或实例状态持有，防止被回收。 */
    public Map<String, Object> retain(String userId, String artifactId, String holder) {
        store.get(userId, artifactId);
        String referenceId = store.retain(userId, artifactId, holder);
        return Map.of("referenceId", referenceId, "artifactId", artifactId, "holder", holder);
    }

    public Map<String, Object> release(String userId, String referenceId) {
        store.release(userId, referenceId);
        return Map.of("released", true);
    }

    /** 回收过期且无有效引用的产物。 */
    public Map<String, Object> reclaim(String userId) {
        int count = store.reclaimExpired(userId, Instant.now());
        return Map.of("reclaimed", count);
    }

    /** 校验类型化产物引用 {@code {artifactId, type}}，要求归属当前用户且状态就绪。 */
    public void requireTypedReference(String userId, JsonNode value, String expectedKind) {
        if (value == null || !value.isObject() || !value.path("artifactId").isTextual()
                || !value.path("type").asText().equals(expectedKind)) {
            throw new OperationFailure("invalid_artifact_reference", 400,
                    "产物引用必须为 {artifactId, type:" + expectedKind + "}", null);
        }
        var artifact = store.get(userId, value.path("artifactId").asText());
        if (!"ready".equals(artifact.status()) || !expectedKind.equals(artifact.kind())) {
            throw new OperationFailure("artifact_not_ready", 409, "产物不存在、类型不符或未就绪", null);
        }
    }

    public void validateAudioReferences(String userId, JsonNode value) {
        if (value.isObject() && value.path("type").asText().equals("audio") && value.has("artifactId")) requireTypedReference(userId, value, "audio");
        else if (value.isContainerNode()) value.forEach(child -> validateAudioReferences(userId, child));
    }

    public void retainAudioReferences(String userId, JsonNode value, String holder) {
        if (value.isObject() && value.path("type").asText().equals("audio") && value.has("artifactId")) {
            requireTypedReference(userId, value, "audio");
            retain(userId, value.path("artifactId").asText(), holder);
        } else if (value.isContainerNode()) value.forEach(child -> retainAudioReferences(userId, child, holder));
    }

    public void releaseHolder(String userId, String holder) { store.releaseHolder(userId, holder); }

    @org.springframework.transaction.annotation.Transactional
    public JsonNode writeState(String userId, String installationId, JsonNode state, java.util.function.Supplier<JsonNode> write) {
        String holder = "state:" + installationId;
        store.releaseHolder(userId, holder);
        retainAudioReferences(userId, state, holder);
        return write.get();
    }

    private static void requireIdentity(String kind, String mime, String hash) {
        requireKindMime(kind, mime);
        if (hash == null || !hash.matches("[0-9a-f]{64}")) throw new OperationFailure("invalid_artifact", 400, "hash 必须为 64 位小写十六进制", null);
    }

    private static void requireKindMime(String kind, String mime) {
        if (kind == null || kind.isBlank() || kind.length() > 32) throw new OperationFailure("invalid_artifact", 400, "kind 必须为 1～32 字符", null);
        if (mime == null || mime.isBlank() || mime.length() > 64) throw new OperationFailure("invalid_artifact", 400, "mime 必须为 1～64 字符", null);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
