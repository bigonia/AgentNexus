package com.zwbd.agentnexus.sdui.app.runtime;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 按安装串行执行统一业务的运行，并给每个安装设排队上限。
 *
 * <p>同一安装的多次 {@code app_invoke} 必须按先后顺序执行（它们读写同一份实例状态），因此按
 * installationId 散列到固定几条单线程跑道；不同安装落在不同跑道时可并行。队列有界且每安装排队上限
 * 64（§5.2），满时如实拒绝为 {@code queue_full}，不无限缓存维持表面成功。</p>
 */
@Slf4j
@Component
public class AppRunQueue {
    private static final int STRIPES = 4;
    private static final int QUEUE_DEPTH = 64;
    private static final int MAX_PENDING_PER_INSTALLATION = 64;

    private final ExecutorService[] stripes;
    private final ConcurrentMap<String, AtomicInteger> pending = new ConcurrentHashMap<>();

    public AppRunQueue() {
        this.stripes = new ExecutorService[STRIPES];
        for (int index = 0; index < STRIPES; index++) {
            final int stripeIndex = index;
            this.stripes[index] = new ThreadPoolExecutor(
                    1, 1, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(QUEUE_DEPTH),
                    runnable -> {
                        Thread thread = new Thread(runnable, "sdui-app-run-" + stripeIndex);
                        thread.setDaemon(true);
                        return thread;
                    },
                    new ThreadPoolExecutor.AbortPolicy());
        }
    }

    /** @return 是否被接受；{@code false} 表示该安装排队已满，任务被丢弃 */
    public boolean enqueue(String installationId, String task, Runnable action) {
        if (action == null) return false;
        AtomicInteger count = pending.computeIfAbsent(installationId, ignored -> new AtomicInteger());
        if (count.incrementAndGet() > MAX_PENDING_PER_INSTALLATION) {
            release(installationId, count);
            log.warn("统一业务运行排队已满: installation={}, task={}", installationId, task);
            return false;
        }
        try {
            stripes[stripeOf(installationId)].execute(() -> {
                try { action.run(); }
                catch (RuntimeException e) {
                    // 跑道线程必须活下来：一个安装的异常不该让同跑道的其他安装停摆
                    log.error("统一业务运行执行异常: installation={}, task={}", installationId, task, e);
                } finally { release(installationId, count); }
            });
            return true;
        } catch (RejectedExecutionException e) {
            release(installationId, count);
            log.warn("统一业务运行队列已满，任务被丢弃: installation={}, task={}", installationId, task);
            return false;
        }
    }

    private void release(String installationId, AtomicInteger count) {
        if (count.decrementAndGet() == 0) pending.remove(installationId, count);
    }

    private int stripeOf(String installationId) {
        return installationId == null ? 0 : Math.floorMod(installationId.hashCode(), STRIPES);
    }

    @PreDestroy
    public void shutdown() {
        for (ExecutorService stripe : stripes) stripe.shutdownNow();
    }
}
