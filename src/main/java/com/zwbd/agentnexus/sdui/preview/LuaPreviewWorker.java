package com.zwbd.agentnexus.sdui.preview;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/** Untrusted Lua runs only in a disposable, unprivileged, offline container. No host fallback. */
@Service
@RequiredArgsConstructor
public class LuaPreviewWorker {
    private final ObjectMapper mapper;
    @Value("${sdui.lua-preview.image:}") private String image;
    @Value("${sdui.lua-preview.runtime:docker}") private String runtime;
    private final Semaphore capacity = new Semaphore(2);
    private final java.util.Set<String> users = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public String identity() { return image; }

    public JsonNode render(String user, JsonNode request) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
        if (image.isBlank()) throw new LuaPreviewException("preview_unavailable: 平台尚未配置隔离渲染镜像");
        // Pin the runtime package instead of silently pulling a mutable tag during a request.
        if (!image.matches(".+@sha256:[a-f0-9]{64}|sha256:[a-f0-9]{64}"))
            throw new LuaPreviewException("preview_unavailable: 渲染镜像必须使用不可变 sha256 身份");
        if (!users.add(user)) throw new LuaPreviewException("preview_busy: 当前用户已有预览请求");
        boolean acquired = capacity.tryAcquire();
        if (!acquired) { users.remove(user); throw new LuaPreviewException("preview_busy: 渲染容量已满，请稍后重试"); }
        String name = "nexus-lua-" + UUID.randomUUID();
        Path input = null, output = null, errors = null;
        Process process = null;
        try {
            byte[] encoded = mapper.writeValueAsBytes(request);
            if (encoded.length > 262144) throw new LuaPreviewException("preview_request_too_large: 请求最多256KiB");
            input = Files.createTempFile("lua-preview-in-", ".json");
            output = Files.createTempFile("lua-preview-out-", ".json");
            errors = Files.createTempFile("lua-preview-err-", ".txt");
            Files.write(input, encoded);
            process = new ProcessBuilder(List.of(runtime, "run", "--rm", "--pull=never", "--name", name,
                    "--network=none", "--read-only", "--user=65534:65534", "--cap-drop=ALL",
                    "--security-opt=no-new-privileges", "--pids-limit=16", "--memory=128m", "--cpus=1",
                    "--tmpfs=/tmp:rw,noexec,nosuid,size=16m", "--log-driver=none", "-i", image))
                    .redirectInput(input.toFile()).redirectOutput(output.toFile()).redirectError(errors.toFile()).start();
            while (!process.waitFor(50, TimeUnit.MILLISECONDS)) {
                if (System.nanoTime() >= deadline) throw new LuaPreviewException("preview_timeout: 预览超过10秒");
                if (Files.size(output) > 3000000 || Files.size(errors) > 65536)
                    throw new LuaPreviewException("preview_output_limit: Worker 输出超过限制");
            }
            if (process.exitValue() != 0) throw new LuaPreviewException("preview_worker_failed: 隔离渲染失败，请检查平台 Worker 状态");
            if (Files.size(output) > 3000000) throw new LuaPreviewException("preview_output_limit");
            return mapper.readTree(Files.readAllBytes(output));
        } catch (java.io.IOException error) {
            throw new LuaPreviewException("preview_unavailable: 无法启动或读取隔离渲染 Worker", error);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt(); throw new LuaPreviewException("preview_interrupted", error);
        } finally {
            if (process != null && process.isAlive()) process.destroyForcibly();
            // Killing docker CLI alone does not stop the container. Always remove by unique name.
            try {
                var remove = new ProcessBuilder(runtime, "rm", "-f", name).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                if (!remove.waitFor(2, TimeUnit.SECONDS)) remove.destroyForcibly();
            } catch (java.io.IOException ignored) { /* Runtime unavailable; no child container was started. */ }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            for (Path path : new Path[]{input, output, errors}) if (path != null) {
                try { Files.deleteIfExists(path); } catch (java.io.IOException ignored) { }
            }
            capacity.release(); users.remove(user);
        }
    }
}
