package com.zwbd.agentnexus.sdui.app.artifact;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** 内容寻址的产物文件存储：按 sha256 去重落盘，元数据在 sdui_app_artifact，文件路径不进业务定义。 */
@Slf4j
@Component
public class AppArtifactFiles {
    private final Path directory;

    public AppArtifactFiles(@Value("${sdui.app.artifact-directory:${java.io.tmpdir}/agentnexus-app-artifacts}") String directory) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    @PostConstruct
    public void initialize() throws IOException {
        Files.createDirectories(directory);
    }

    public void write(String hash, byte[] bytes) {
        Path file = path(hash);
        if (Files.exists(file)) return; // 幂等：同 hash 内容相同
        try {
            Files.createDirectories(file.getParent());
            Files.write(file, bytes);
        } catch (IOException e) {
            throw new IllegalStateException("产物文件写入失败", e);
        }
    }

    /** Copies with a bounded buffer; long recordings never become one in-memory byte array. */
    public void write(String hash, Path source) {
        Path target = path(hash);
        if (Files.exists(target)) return;
        Path pending = null;
        try {
            Files.createDirectories(target.getParent());
            pending = Files.createTempFile(target.getParent(), "artifact-", ".pending");
            Files.copy(source, pending, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.move(pending, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException("产物文件写入失败", e);
        } finally {
            if (pending != null) try { Files.deleteIfExists(pending); } catch (IOException ignored) { }
        }
    }

    public byte[] read(String hash) {
        try {
            return Files.readAllBytes(path(hash));
        } catch (IOException e) {
            throw new IllegalStateException("产物内容不可用", e);
        }
    }

    public void delete(String hash) {
        try {
            Files.deleteIfExists(path(hash));
        } catch (IOException e) {
            log.warn("产物文件回收失败，稍后重试: hash={}", hash);
        }
    }

    private Path path(String hash) {
        return directory.resolve(hash.substring(0, 2)).resolve(hash);
    }
}
