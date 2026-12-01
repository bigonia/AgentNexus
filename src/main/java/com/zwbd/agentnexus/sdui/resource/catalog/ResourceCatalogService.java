package com.zwbd.agentnexus.sdui.resource.catalog;

import com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialReferenceService;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.resource.catalog.persistence.SduiResourceEntity;
import com.zwbd.agentnexus.sdui.resource.catalog.persistence.SduiResourceRepository;
import com.zwbd.agentnexus.sdui.resource.sync.persistence.ResourceSyncJobRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class ResourceCatalogService {
    private final SduiResourceRepository resources;
    private final ResourceContentStore contentStore;
    private final ResourceSyncJobRepository jobs;
    private final ResourceFileCleanupService fileCleanup;
    private final BusinessMaterialReferenceService materialReferences;

    @Transactional(readOnly = true)
    public List<ResourceView> list() {
        return list(null);
    }

    /** Business input types are explicit: unsupported types never fall back to all materials. */
    @Transactional(readOnly = true)
    public List<ResourceView> list(String valueType) {
        String resourceType = valueType == null ? null : switch (valueType) {
            case "audio" -> "pcm_s16le";
            case "image" -> "image";
            default -> "";
        };
        if ("".equals(resourceType)) return List.of();
        List<SduiResourceEntity> matches = resourceType == null
                ? resources.findAllByOrderByUpdatedAtDesc() : resources.findAllByOrderByUpdatedAtDesc().stream()
                        .filter(r -> "image".equals(resourceType) ? SdrResourceCodec.isImage(r.getType())
                                : resourceType.equals(r.getType())).toList();
        return matches.stream().map(ResourceCatalogService::view).toList();
    }

    @Transactional(readOnly = true)
    public Optional<ResourceDetail> find(String resourceId) {
        return resources.findById(resourceId).map(resource -> new ResourceDetail(view(resource)));
    }

    @Transactional
    public ResourceDetail create(String typeName, String title, String artist, List<String> tags,
                                 InputStream content) throws IOException {
        SdrResourceCodec.Type type = SdrResourceCodec.Type.fromWireName(typeName);
        validateTitle(title);
        Path staged = contentStore.stage(content);
        boolean published = false;
        try {
            SdrResourceCodec.ValidatedResource validated = SdrResourceCodec.validate(staged, type);
            if (resources.existsBySha256(validated.sha256())) throw new DuplicateResourceException();

            String userId = GlobalContext.getUserId();
            String storageKey = contentStore.storageKeyFor(userId, validated.sha256());
            fileCleanup.cancelPending(userId, storageKey);
            contentStore.publish(staged, userId, validated.sha256());
            published = true;
            SduiResourceEntity resource = new SduiResourceEntity();
            resource.setId(UUID.randomUUID().toString());
            resource.setType(validated.type().wireName());
            resource.setSha256(validated.sha256());
            resource.setSize(validated.size());
            resource.setStorageKey(storageKey);
            resource.setTechnicalMetadata(technicalMetadata(validated));
            resource.setTitle(title.trim());
            resource.setArtist(clean(artist));
            resource.setTags(normalizeTags(tags));
            resource.setUpdatedAt(LocalDateTime.now());
            try {
                return new ResourceDetail(view(resources.saveAndFlush(resource)));
            } catch (DataIntegrityViolationException concurrentDuplicate) {
                throw new DuplicateResourceException();
            }
        } finally {
            if (!published) Files.deleteIfExists(staged);
        }
    }

    @Transactional
    public boolean delete(String resourceId) {
        SduiResourceEntity resource = resources.findByIdForUpdate(resourceId).orElse(null);
        if (resource == null) return false;
        if (jobs.existsBySha256AndKindAndStateIn(resource.getSha256(), "transfer",
                List.of("queued", "running", "paused", "cancelling"))) {
            throw new IllegalStateException("resource has an active import; cancel it before deleting");
        }
        materialReferences.assertCatalogRemovable(resourceId);
        String storageKey = resource.getStorageKey();
        String userId = resource.getUserId();
        fileCleanup.enqueue(userId, storageKey);
        resources.delete(resource);
        resources.flush();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    fileCleanup.deleteNow(userId, storageKey);
                } catch (RuntimeException persistenceFailure) {
                    org.slf4j.LoggerFactory.getLogger(ResourceCatalogService.class).error(
                            "Unable to process queued SD resource file cleanup for {}", storageKey, persistenceFailure);
                }
            }
        });
        return true;
    }

    /** Read tenant-owned source with a bounded payload and verify it before exposing text. */
    @Transactional(readOnly = true)
    public String readLuaSource(String resourceId) throws IOException {
        var resource = resources.findById(resourceId)
                .orElseThrow(() -> new IllegalArgumentException("页面模块不存在或无权访问"));
        if (!"lua_ui".equals(resource.getType())) throw new IllegalArgumentException("资源不是 Lua 页面模块");
        byte[] encoded;
        try (var input = contentStore.open(resource.getStorageKey())) {
            encoded = input.readNBytes(SdrResourceCodec.HEADER_SIZE + 65536 + 1);
        }
        var validated = SdrResourceCodec.validate(encoded, SdrResourceCodec.Type.LUA_UI);
        if (!validated.sha256().equals(resource.getSha256())) throw new IllegalStateException("页面模块文件与资源摘要不一致");
        return new String(encoded, SdrResourceCodec.HEADER_SIZE, encoded.length - SdrResourceCodec.HEADER_SIZE,
                java.nio.charset.StandardCharsets.UTF_8);
    }

    @Transactional(readOnly = true)
    public byte[] readResourceChunk(String resourceId, long offset, int maxBytes) throws IOException {
        SduiResourceEntity resource = resources.findById(resourceId)
                .orElseThrow(() -> new IllegalArgumentException("resource not found"));
        return contentStore.readChunk(resource.getStorageKey(), offset, maxBytes);
    }

    @Transactional(readOnly = true)
    public Optional<SdrPreviewConverter.Preview> preview(String resourceId) throws IOException {
        var resource = resources.findById(resourceId).orElse(null);
        if (resource == null) return Optional.empty();
        if ("lua_ui".equals(resource.getType())) return Optional.empty();
        try (InputStream input = contentStore.open(resource.getStorageKey())) {
            byte[] bytes = input.readNBytes(SdrResourceCodec.MAX_RESOURCE_BYTES + 1);
            return Optional.of(SdrPreviewConverter.convert(bytes, SdrResourceCodec.Type.fromWireName(resource.getType())));
        }
    }

    private static Map<String, Object> technicalMetadata(SdrResourceCodec.ValidatedResource validated) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("type", validated.type().wireName());
        metadata.put("size", validated.size());
        metadata.put("sha256", validated.sha256());
        if (validated.width() > 0) metadata.put("width", validated.width());
        if (validated.height() > 0) metadata.put("height", validated.height());
        if (validated.bitsPerIndex() > 0) metadata.put("bitsPerIndex", validated.bitsPerIndex());
        if (validated.paletteEntries() > 0) metadata.put("paletteEntries", validated.paletteEntries());
        if (validated.sampleRate() > 0) metadata.put("sampleRate", validated.sampleRate());
        if (validated.channels() > 0) metadata.put("channels", validated.channels());
        return metadata;
    }

    private static ResourceView view(SduiResourceEntity entity) {
        return new ResourceView(entity.getId(), entity.getSha256(), entity.getType(), entity.getSize(),
                entity.getTitle(), entity.getArtist(), List.copyOf(entity.getTags()),
                Map.copyOf(entity.getTechnicalMetadata()), entity.getCreatedAt());
    }

    private static void validateTitle(String title) {
        if (title == null || title.isBlank() || title.trim().length() > 200) {
            throw new IllegalArgumentException("title must contain 1 to 200 characters");
        }
    }

    private static String clean(String value) {
        if (value == null || value.isBlank()) return null;
        String trimmed = value.trim();
        if (trimmed.length() > 200) throw new IllegalArgumentException("metadata field exceeds 200 characters");
        return trimmed;
    }

    private static List<String> normalizeTags(List<String> tags) {
        if (tags == null) return List.of();
        if (tags.size() > 32) throw new IllegalArgumentException("at most 32 tags are allowed");
        return tags.stream().map(tag -> {
            if (tag == null || tag.isBlank() || tag.trim().length() > 64) {
                throw new IllegalArgumentException("tags must contain 1 to 64 characters");
            }
            return tag.trim();
        }).distinct().toList();
    }

    public record ResourceView(String id, String sha256, String type, long size, String title, String artist,
                               List<String> tags, Map<String, Object> technicalMetadata, LocalDateTime createdAt) {}
    public record ResourceDetail(ResourceView resource) {}
    public static final class DuplicateResourceException extends RuntimeException {
        public DuplicateResourceException() { super("resource already exists"); }
    }
}
