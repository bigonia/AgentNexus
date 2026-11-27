package com.zwbd.agentnexus.sdui.resource.catalog;

import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/** One catalog ingestion path, including uploads scoped to the owning user of a device. */
@Service
@RequiredArgsConstructor
public class ResourceUploadService {
    private final ResourceCatalogService resources;
    private final SdrMp3Converter mp3;
    private final SdCommandService commands;

    /** Adapt a source image for this device before hashing/publishing its SD object. */
    public ResourceCatalogService.ResourceDetail createForDevice(String deviceId, String type, MultipartFile file)
            throws IOException {
        String name = file.getOriginalFilename();
        String lower = name == null ? "" : name.toLowerCase(Locale.ROOT);
        boolean image = lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg");
        if (!image) return create(type, file);
        if (!"image".equals(type) && !SdrResourceCodec.isImage(type)) throw new IllegalArgumentException("请选择 PNG/JPEG 类型");
        if (file.isEmpty() || file.getSize() > 16L * 1024 * 1024) throw new IllegalArgumentException("图片源文件必须为 1–16 MiB");
        var info = commands.execute(deviceId, V2Names.DISPLAY_INFO_GET, null,
                V2Names.DISPLAY_INFO_EVENT, null, 10_000).join();
        if (!info.completed()) throw new IllegalArgumentException(info.error() == null ? "屏幕信息未确认" : info.error());
        int width = info.event().path("width").asInt(), height = info.event().path("height").asInt();
        byte[] source;
        try (var input = file.getInputStream()) { source = input.readNBytes(16 * 1024 * 1024 + 1); }
        ScreenImageCodec.Image prepared;
        try {
            prepared = ScreenImageCodec.inspect(source);
            if (prepared.width() != width || prepared.height() != height) prepared = ScreenImageCodec.prepare(source, width, height);
        } catch (IllegalArgumentException needsComposition) { prepared = ScreenImageCodec.prepare(source, width, height); }
        if (prepared.bytes().length > info.event().path("max_image_bytes").asInt(0))
            throw new IllegalArgumentException("适配后的图片超过终端文件上限");
        byte[] encoded = SdrResourceCodec.encodeImage(prepared.bytes());
        String title = name.replace('\\', '/');
        title = title.substring(title.lastIndexOf('/') + 1);
        return resources.create(prepared.format(), title, null, List.of(), new ByteArrayInputStream(encoded));
    }

    public ResourceCatalogService.ResourceDetail create(String type, MultipartFile file) throws IOException {
        if (file.isEmpty()) throw new IllegalArgumentException("resource file is empty");
        String name = file.getOriginalFilename();
        if (name == null || name.isBlank()) throw new IllegalArgumentException("resource filename is required");
        String title = name.replace('\\', '/');
        title = title.substring(title.lastIndexOf('/') + 1);
        String lower = name.toLowerCase(Locale.ROOT);
        boolean image = lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg");
        boolean audio = lower.endsWith(".wav") || lower.endsWith(".mp3");
        if (file.getSize() > (audio ? 16L : 8L) * 1024 * 1024) throw new IllegalArgumentException("source upload too large");
        byte[] encoded;
        try (var input = file.getInputStream()) {
            if (image) {
                if (!"image".equals(type) && !SdrResourceCodec.isImage(type)) throw new IllegalArgumentException("请选择 PNG/JPEG 类型");
                encoded = new SdrImageConverter().convert(input);
                type = SdrResourceCodec.validate(encoded, null).type().wireName();
            } else if (audio) {
                if (!"pcm_s16le".equals(type)) throw new IllegalArgumentException("请选择音频类型");
                encoded = lower.endsWith(".mp3") ? mp3.convert(input) : new SdrPcmConverter().convertWav(input);
            } else if (lower.endsWith(".lua")) {
                if (!"lua_ui".equals(type)) throw new IllegalArgumentException("请选择 Lua UI 类型");
                encoded = SdrResourceCodec.encodeLua(input.readNBytes(65537));
            } else {
                return resources.create(type, title, null, List.of(), input);
            }
        }
        return resources.create(type, title, null, List.of(), new ByteArrayInputStream(encoded));
    }
}
