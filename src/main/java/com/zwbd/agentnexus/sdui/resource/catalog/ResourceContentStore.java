package com.zwbd.agentnexus.sdui.resource.catalog;

import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.StandardOpenOption;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.stream.Stream;

/** Tenant-isolated, content-addressed SDR1 storage. */
@Component
public class ResourceContentStore {
    private static final long MAX_UPLOAD_BYTES = SdrResourceCodec.MAX_RESOURCE_BYTES;
    private final Path root;

    public ResourceContentStore(@Value("${sdui.resources.root:upload-dir/sdui-resources}") String root) {
        this.root = Path.of(root).toAbsolutePath().normalize();
    }

    @PostConstruct
    void initialize() throws IOException {
        Files.createDirectories(root.resolve(".tmp"));
        cleanupTemporaryFiles();
    }

    public Path stage(InputStream input) throws IOException {
        Path staged = Files.createTempFile(root.resolve(".tmp"), "resource-", ".upload");
        boolean complete = false;
        try (input; var output = Files.newOutputStream(staged)) {
            byte[] buffer = new byte[8192];
            long written = 0;
            for (int count; (count = input.read(buffer)) >= 0;) {
                if (count == 0) continue;
                written += count;
                if (written > MAX_UPLOAD_BYTES) throw new IllegalArgumentException("SDR1 upload exceeds 8 MiB");
                output.write(buffer, 0, count);
            }
            complete = true;
            return staged;
        } finally {
            if (!complete) Files.deleteIfExists(staged);
        }
    }

    public String publish(Path staged, String tenantId, String sha256) throws IOException {
        String key = storageKeyFor(tenantId, sha256);
        Path target = resolve(key);
        Files.createDirectories(target.getParent());
        if (Files.exists(target)) {
            Files.deleteIfExists(staged);
            return key;
        }
        try {
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(staged, target);
        } catch (java.nio.file.FileAlreadyExistsException e) {
            Files.deleteIfExists(staged);
        }
        return key;
    }

    public String storageKeyFor(String tenantId, String sha256) {
        if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid resource SHA-256");
        }
        String tenantKey = digest(tenantId);
        return tenantKey + "/" + sha256.substring(0, 2) + "/" + sha256 + ".sdr";
    }

    public InputStream open(String storageKey) throws IOException {
        return Files.newInputStream(resolve(storageKey));
    }

    public void delete(String storageKey) throws IOException {
        Files.deleteIfExists(resolve(storageKey));
    }

    public byte[] readChunk(String storageKey, long offset, int maxBytes) throws IOException {
        if (offset < 0 || maxBytes < 1 || maxBytes > 4096) throw new IllegalArgumentException("invalid resource read range");
        try (FileChannel channel = FileChannel.open(resolve(storageKey), StandardOpenOption.READ)) {
            if (offset > channel.size()) throw new IllegalArgumentException("resource read offset exceeds file size");
            int length = (int) Math.min(maxBytes, channel.size() - offset);
            ByteBuffer buffer = ByteBuffer.allocate(length);
            channel.position(offset);
            while (buffer.hasRemaining()) {
                if (channel.read(buffer) < 0) throw new IOException("unexpected end of resource file");
            }
            return buffer.array();
        }
    }

    private Path resolve(String key) {
        if (key == null || key.isBlank() || key.startsWith("/") || key.contains("\\")) {
            throw new IllegalArgumentException("Invalid resource storage key");
        }
        Path path = root.resolve(key).normalize();
        if (!path.startsWith(root) || path.startsWith(root.resolve(".tmp"))) {
            throw new IllegalArgumentException("Invalid resource storage key");
        }
        return path;
    }

    private void cleanupTemporaryFiles() throws IOException {
        Path temp = root.resolve(".tmp");
        FileTime cutoff = FileTime.fromMillis(System.currentTimeMillis() - 24L * 60 * 60 * 1000);
        try (Stream<Path> files = Files.list(temp)) {
            for (Path file : files.toList()) {
                if (Files.isRegularFile(file) && Files.getLastModifiedTime(file).compareTo(cutoff) < 0) {
                    Files.deleteIfExists(file);
                }
            }
        }
    }

    private static String digest(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
