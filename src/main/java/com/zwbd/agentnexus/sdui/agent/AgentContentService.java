package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.catalog.SdrImageConverter;
import com.zwbd.agentnexus.sdui.resource.catalog.SdrMp3Converter;
import com.zwbd.agentnexus.sdui.resource.catalog.SdrPcmConverter;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Bounded, short-lived uploads; models pass handles rather than binary payloads. */
@Service
@RequiredArgsConstructor
public class AgentContentService {
    public static final int MAX_FILE_BYTES = 16 * 1024 * 1024;
    private static final long TTL_MS = 30 * 60_000L;
    private final ResourceCatalogService catalog;
    private final SdrMp3Converter mp3;
    private final Map<String, Upload> uploads = new HashMap<>();

    public record Upload(String owner, String client, String name, byte[] bytes, long expiresAt) { }

    public synchronized Map<String, Object> upload(String filename, InputStream input) throws IOException {
        purge();
        if (uploads.size() >= 64 || uploads.values().stream().mapToLong(u -> u.bytes().length).sum() >= 64L * 1024 * 1024)
            throw new IllegalStateException("临时上传空间已满，请稍后重试");
        byte[] bytes = input.readNBytes(MAX_FILE_BYTES + 1);
        if (bytes.length == 0 || bytes.length > MAX_FILE_BYTES) throw new IllegalArgumentException("文件必须为 1 字节至 16 MiB");
        if (uploads.values().stream().mapToLong(u -> u.bytes().length).sum() + bytes.length > 64L * 1024 * 1024)
            throw new IllegalStateException("临时上传空间不足");
        String name = filename == null ? "upload" : filename.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1);
        String id = UUID.randomUUID().toString();
        long expiresAt = System.currentTimeMillis() + TTL_MS;
        uploads.put(id, new Upload(GlobalContext.getUserId(), TerminalSceneService.clientId(), name, bytes, expiresAt));
        return Map.of("ok", true, "fileId", id, "name", name, "bytes", bytes.length, "expiresAt", expiresAt);
    }

    public synchronized Upload require(String id) {
        purge();
        var upload = uploads.get(id);
        if (upload == null || !upload.owner().equals(GlobalContext.getUserId())
                || !upload.client().equals(TerminalSceneService.clientId()))
            throw new IllegalArgumentException("文件不存在、已过期或不属于当前调用方，请重新上传");
        return upload;
    }

    public ResourceCatalogService.ResourceDetail save(String fileId, String kind, String title) {
        var upload = require(fileId);
        String name = upload.name().toLowerCase(Locale.ROOT);
        try (var input = new ByteArrayInputStream(upload.bytes())) {
            byte[] converted;
            String type;
            if ("image".equals(kind)) {
                converted = new SdrImageConverter().convert(input);
                type = com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec.validate(converted, null).type().wireName();
            } else if ("audio".equals(kind)) {
                converted = name.endsWith(".mp3") ? mp3.convert(input) : new SdrPcmConverter().convertWav(input);
                type = "pcm_s16le";
            } else throw new IllegalArgumentException("素材类型必须为 image 或 audio");
            return catalog.create(type, title, null, List.of(), new ByteArrayInputStream(converted));
        } catch (IOException e) {
            throw new IllegalArgumentException("无法读取或转换素材", e);
        }
    }

    @Scheduled(fixedDelay = 60_000)
    public synchronized void purge() {
        long now = System.currentTimeMillis();
        uploads.values().removeIf(upload -> upload.expiresAt() <= now);
    }
}
