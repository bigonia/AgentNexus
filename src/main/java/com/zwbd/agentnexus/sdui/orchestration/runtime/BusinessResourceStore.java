package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.AudioPayload;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/** 按部署与执行标识隔离产物；挂起时原子持久化，结束时清理。 */
public final class BusinessResourceStore {
    private final Path directory;
    private final ObjectMapper mapper = new ObjectMapper();
    private final Map<String, Map<String, Object>> latest = new LinkedHashMap<>();

    public BusinessResourceStore(Path directory) {
        this.directory = directory;
    }

    public synchronized Map<String, Object> snapshot(String deploymentId) {
        if (latest.containsKey(deploymentId)) return new LinkedHashMap<>(latest.get(deploymentId));
        Path file = file(deploymentId);
        Map<String, Object> result = new LinkedHashMap<>();
        if (!Files.exists(file)) return result;
        try {
            JsonNode root = mapper.readTree(file.toFile());
            root.fields().forEachRemaining(entry -> {
                JsonNode resource = entry.getValue();
                Object value = switch (resource.path("kind").asText()) {
                    case "audio" -> decodeAudio(resource.get("value"));
                    case "recording" -> new RecordingProduct(decodeAudio(resource.path("value").get("audio")),
                            resource.path("value").path("text").isTextual() ? resource.path("value").path("text").asText() : null,
                            resource.path("value").path("transcriptionError").isTextual()
                                    ? resource.path("value").path("transcriptionError").asText() : null);
                    default -> mapper.convertValue(resource.get("value"), Object.class);
                };
                result.put(entry.getKey(), value);
            });
            latest.put(deploymentId, result);
            return new LinkedHashMap<>(result);
        } catch (IOException e) {
            throw new IllegalStateException("读取业务共享资源失败", e);
        }
    }

    public synchronized void put(String deploymentId, String name, Object value) {
        Map<String, Object> values = snapshot(deploymentId);
        if (value == null) values.remove(name);
        else values.put(name, value);
        Map<String, Object> encoded = new LinkedHashMap<>();
        values.forEach((key, item) -> encoded.put(key,
                Map.of("kind", item instanceof RecordingProduct ? "recording" : item instanceof AudioPayload ? "audio" : "value", "value", item)));
        Path temporary = null;
        try {
            Files.createDirectories(directory);
            temporary = Files.createTempFile(directory, "resource-", ".tmp");
            mapper.writeValue(temporary.toFile(), encoded);
            Files.move(temporary, file(deploymentId), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            latest.put(deploymentId, values);
        } catch (IOException e) {
            throw new IllegalStateException("保存业务共享资源失败", e);
        } finally {
            if (temporary != null) {
                try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
            }
        }
    }

    public synchronized void delete(String scopeId) {
        latest.remove(scopeId);
        try {
            Files.deleteIfExists(file(scopeId));
        } catch (IOException error) {
            throw new IllegalStateException("清理已结束执行的产物失败", error);
        }
    }

    private AudioPayload decodeAudio(JsonNode node) {
        try {
            return new AudioPayload(node.path("pcm").binaryValue(), node.path("sampleRate").asInt(),
                    node.path("channels").asInt(), node.path("bitsPerSample").asInt());
        } catch (IOException e) {
            throw new IllegalStateException("读取音频资源失败", e);
        }
    }

    private Path file(String deploymentId) {
        return directory.resolve(Base64.getUrlEncoder().withoutPadding()
                .encodeToString(deploymentId.getBytes(StandardCharsets.UTF_8)) + ".json");
    }
}
