package com.zwbd.agentnexus.sdui.resource.catalog;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.UnsupportedAudioFileException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;

/** WAV to fixed 22050 Hz mono signed 16-bit little-endian SDR1 PCM. */
public final class SdrPcmConverter {
    private static final int MAX_INPUT_BYTES = 16 * 1024 * 1024;
    private static final int MAX_PCM_BYTES = SdrResourceCodec.MAX_RESOURCE_BYTES - SdrResourceCodec.HEADER_SIZE;

    public byte[] convertWav(InputStream input) throws IOException {
        byte[] source = boundedRead(input);
        try (AudioInputStream decoded = AudioSystem.getAudioInputStream(new ByteArrayInputStream(source))) {
            AudioFormat target = new AudioFormat(AudioFormat.Encoding.PCM_SIGNED, 22_050, 16, 1, 2, 22_050, false);
            try (AudioInputStream converted = AudioSystem.getAudioInputStream(target, decoded);
                 ByteArrayOutputStream pcm = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = converted.read(buffer)) >= 0) {
                    if (count == 0) continue;
                    if (pcm.size() + count > MAX_PCM_BYTES) throw new IllegalArgumentException("converted PCM exceeds the 8 MiB SDR1 limit");
                    pcm.write(buffer, 0, count);
                }
                byte[] resource = SdrResourceCodec.encodePcm(pcm.toByteArray());
                SdrResourceCodec.validate(resource, SdrResourceCodec.Type.PCM_S16LE);
                return resource;
            }
        } catch (UnsupportedAudioFileException e) {
            throw new IllegalArgumentException("unsupported audio file; upload WAV or SDR1 PCM", e);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("unable to convert WAV to 22050 Hz mono PCM", e);
        }
    }

    private static byte[] boundedRead(InputStream input) throws IOException {
        try (input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) >= 0) {
                if (count == 0) continue;
                if (output.size() + count > MAX_INPUT_BYTES) throw new IllegalArgumentException("audio upload exceeds 16 MiB");
                output.write(buffer, 0, count);
            }
            return output.toByteArray();
        }
    }
}
