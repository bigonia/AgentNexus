package com.zwbd.agentnexus.sdui.resource.catalog;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** MP3 to fixed 22050 Hz mono signed 16-bit little-endian SDR1 PCM. */
@Component
public final class SdrMp3Converter {
    private static final int MAX_INPUT_BYTES = 16 * 1024 * 1024;
    private static final int MAX_PCM_BYTES = SdrResourceCodec.MAX_RESOURCE_BYTES - SdrResourceCodec.HEADER_SIZE;
    private final String ffmpegPath;

    public SdrMp3Converter(@Value("${sdui.audio.ffmpeg-path:ffmpeg}") String ffmpegPath) {
        this.ffmpegPath = ffmpegPath;
    }

    public byte[] convert(InputStream input) throws IOException {
        byte[] source = input.readNBytes(MAX_INPUT_BYTES + 1);
        if (source.length > MAX_INPUT_BYTES) throw new IllegalArgumentException("audio upload exceeds 16 MiB");
        Path directory = Files.createTempDirectory("resource_mp3_");
        Path sourceFile = directory.resolve("source.mp3");
        Path pcmFile = directory.resolve("output.pcm");
        Process process = null;
        try {
            Files.write(sourceFile, source);
            process = new ProcessBuilder(ffmpegPath, "-nostdin", "-v", "error", "-y",
                    "-f", "mp3", "-i", sourceFile.toString(), "-map", "0:a:0", "-vn",
                    "-acodec", "pcm_s16le", "-ar", "22050", "-ac", "1", "-f", "s16le",
                    "-fs", String.valueOf(MAX_PCM_BYTES + 8192L), pcmFile.toString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                throw new IllegalArgumentException("MP3 conversion timed out");
            }
            if (process.exitValue() != 0 || !Files.exists(pcmFile) || Files.size(pcmFile) == 0) {
                throw new IllegalArgumentException("unable to decode MP3 audio");
            }
            if (Files.size(pcmFile) > MAX_PCM_BYTES) {
                throw new IllegalArgumentException("converted PCM exceeds the 8 MiB SDR1 limit");
            }
            byte[] resource = SdrResourceCodec.encodePcm(Files.readAllBytes(pcmFile));
            SdrResourceCodec.validate(resource, SdrResourceCodec.Type.PCM_S16LE);
            return resource;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalArgumentException("MP3 conversion interrupted", e);
        } catch (IOException e) {
            throw new IllegalArgumentException("unable to convert MP3; check sdui.audio.ffmpeg-path", e);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                try { process.waitFor(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            Files.deleteIfExists(pcmFile);
            Files.deleteIfExists(sourceFile);
            Files.deleteIfExists(directory);
        }
    }
}
