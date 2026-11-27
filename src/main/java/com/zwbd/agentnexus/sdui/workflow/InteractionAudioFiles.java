package com.zwbd.agentnexus.sdui.workflow;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Short-lived PCM only; never writes the user's reusable material catalogue. */
@Component
@Slf4j
public class InteractionAudioFiles {
    private static final int MAX_BYTES = 1_323_000;
    private final Path directory;
    private final Set<Path> active = ConcurrentHashMap.newKeySet();

    public InteractionAudioFiles(@Value("${sdui.interaction.audio-directory:${java.io.tmpdir}/agentnexus-interaction}") String directory) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    @PostConstruct public void initialize() throws IOException { Files.createDirectories(directory); sweep(); }

    public Path create(byte[] pcm) {
        if (pcm == null || pcm.length == 0 || pcm.length > MAX_BYTES || pcm.length % 2 != 0)
            throw new IllegalArgumentException("录音必须是30秒以内的完整PCM");
        Path file = null;
        try {
            file = Files.createTempFile(directory, "voice-", ".pcm");
            active.add(file);
            Files.write(file, pcm);
            return file;
        } catch (IOException e) { delete(file); throw new IllegalStateException("临时音频准备失败", e); }
    }

    public Path copy(Path file) { return create(read(file)); }

    public byte[] read(Path file) {
        if (file == null || !active.contains(file) || !file.getParent().equals(directory))
            throw new IllegalArgumentException("音频引用已失效");
        try {
            if (Files.size(file) > MAX_BYTES) throw new IllegalArgumentException("语音超过大小限制");
            return Files.readAllBytes(file);
        } catch (IOException e) { throw new IllegalStateException("临时音频不可用", e); }
    }

    public void delete(Path file) {
        if (file == null) return;
        active.remove(file);
        if (!file.getParent().equals(directory)) return;
        try { Files.deleteIfExists(file); }
        catch (IOException e) { log.warn("临时互动音频回收失败，将稍后重试"); }
    }

    @Scheduled(fixedDelay = 60_000)
    public void sweep() {
        long cutoff = System.currentTimeMillis() - Duration.ofMinutes(10).toMillis();
        try (var files = Files.newDirectoryStream(directory, "voice-*.pcm")) {
            for (Path file : files) {
                if (!active.contains(file) && Files.getLastModifiedTime(file).toMillis() < cutoff)
                    Files.deleteIfExists(file);
            }
        } catch (IOException e) { log.warn("临时互动音频目录暂不能清理"); }
    }

    @jakarta.annotation.PreDestroy
    public void shutdown() { for(Path file:Set.copyOf(active)) delete(file); }
}
