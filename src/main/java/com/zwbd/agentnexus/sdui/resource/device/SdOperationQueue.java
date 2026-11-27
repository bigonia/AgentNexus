package com.zwbd.agentnexus.sdui.resource.device;

import jakarta.annotation.PreDestroy;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Supplier;

/** Serializes complete SD mutations, including all asynchronous blocks and final confirmation. */
@Component
public class SdOperationQueue {
    private final Map<String, CompletableFuture<Void>> tails = new HashMap<>();
    private final Map<String, Integer> depths = new HashMap<>();
    private final ExecutorService workers = Executors.newFixedThreadPool(4, task -> {
        Thread thread = new Thread(task, "sdui-sd-operation");
        thread.setDaemon(true);
        return thread;
    });

    public synchronized <T> CompletableFuture<T> submit(String device, Supplier<CompletableFuture<T>> operation) {
        int depth = depths.getOrDefault(device, 0);
        if (depth >= 64) return CompletableFuture.failedFuture(new RejectedExecutionException("sd_queue_full"));
        depths.put(device, depth + 1);
        CompletableFuture<Void> previous = tails.getOrDefault(device, CompletableFuture.completedFuture(null));
        CompletableFuture<T> result = previous.handle((value, error) -> null)
                .thenComposeAsync(ignored -> operation.get(), workers);
        CompletableFuture<Void> tail = result.handle((value, error) -> null);
        tails.put(device, tail);
        tail.whenComplete((value, error) -> {
            synchronized (this) {
                tails.remove(device, tail);
                depths.computeIfPresent(device, (key, count) -> count <= 1 ? null : count - 1);
            }
        });
        return result;
    }

    @PreDestroy
    public void close() { workers.shutdownNow(); }
}
