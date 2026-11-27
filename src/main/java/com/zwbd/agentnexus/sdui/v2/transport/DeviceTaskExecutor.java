package com.zwbd.agentnexus.sdui.v2.transport;

import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 把"由设备消息触发的重活"搬离连接的读线程，并按设备串行。
 *
 * <p>它只解决一个具体问题：{@code platform.interaction} 触发的平台续接里包含 TTS 合成与音频下行，
 * 每一步都要 {@code await} 本设备的回包。这样的处理如果直接跑在连接的读线程上，<b>该设备的后续入站
 * 消息也就没人读了</b>——包括这次 await 正在等的那条结果帧。于是每个平台步骤都以 {@code timeout}
 * 结束，而终端侧明明立刻回了 {@code ok}。实测过一次：请求发出、终端秒回、平台侧却等到超时才失败。</p>
 *
 * <p>迁移到这里的另一个理由与正确性无关但与工程性有关：TTS 可能要秒级，占着读线程会让"平台很忙"
 * 表现为"设备没反应"。</p>
 *
 * <h2>为什么是"分条串行"而不是一个大池</h2>
 * <p>同一条业务流程的多次续接必须<b>按先后顺序</b>接上（R14：续接不限次数，按顺序接上同一次业务流程）。
 * 丢进共享线程池会失去这个顺序：两次快速上报可能并发或倒序执行，而它们读写的是同一份运行上下文。
 * 因此按 deviceId 散列到固定几条<b>单线程</b>跑道：同一设备永远落在同一条上（顺序有保证），
 * 线程数又有上界（不会一台设备一条线程）。</p>
 *
 * <h2>为什么队列是有界的</h2>
 * <p>02_SYSTEM_BOUNDARY.md §3「不允许通过无限缓存维持表面成功」。队列满时如实拒绝并记 WARN，
 * 不阻塞调用方（调用方是连接读线程），也不退回调用方线程执行（那等于把这个类要去掉的问题又装回来）。</p>
 *
 * <p>丢掉一条交互上报的后果是"这次续接没发生"，平台侧有日志可查；而阻塞读线程的后果是整条连接
 * 失能。两者之间没有任何犹豫的余地。</p>
 */
@Slf4j
@Component
public class DeviceTaskExecutor {

    private final ExecutorService[] stripes;
    private final ThreadLocal<String> currentDevice = new ThreadLocal<>();

    public DeviceTaskExecutor(V2ProtocolProperties properties) {
        int stripeCount = Math.max(1, properties.getDeviceTaskStripes());
        int queueDepth = Math.max(1, properties.getDeviceTaskQueueDepth());
        this.stripes = new ExecutorService[stripeCount];
        for (int index = 0; index < stripeCount; index++) {
            final int stripeIndex = index;
            this.stripes[index] = new ThreadPoolExecutor(
                    1, 1, 0L, TimeUnit.MILLISECONDS,
                    new ArrayBlockingQueue<>(queueDepth),
                    runnable -> {
                        Thread thread = new Thread(runnable, "sdui-v2-device-task-" + stripeIndex);
                        thread.setDaemon(true);
                        return thread;
                    },
                    new ThreadPoolExecutor.AbortPolicy());
        }
    }

    /**
     * 按设备串行执行一段任务。
     *
     * @param deviceId 设备标识，决定落在哪条跑道
     * @param task     任务名，只用于日志定位
     * @return 是否被接受；{@code false} 表示该跑道队列已满，任务已被丢弃
     */
    public boolean execute(String deviceId, String task, Runnable action) {
        if (action == null) {
            return false;
        }
        ExecutorService stripe = stripes[stripeOf(deviceId)];
        try {
            stripe.execute(() -> {
                currentDevice.set(deviceId);
                try {
                    action.run();
                } catch (RuntimeException e) {
                    // 跑道线程必须活下来：一个设备的任务抛异常不该让同跑道的其他设备停摆
                    log.error("设备任务执行异常: device={}, task={}", deviceId, task, e);
                } finally { currentDevice.remove(); }
            });
            return true;
        } catch (RejectedExecutionException e) {
            log.warn("设备任务队列已满，任务被丢弃: device={}, task={}, stripes={}",
                    deviceId, task, stripes.length);
            return false;
        }
    }

    /** Submit a short admission/configuration task; callers may await outside the device lane. */
    public <T> java.util.concurrent.CompletableFuture<T> submit(String deviceId, String task,
            java.util.function.Supplier<T> action) {
        var result = new java.util.concurrent.CompletableFuture<T>();
        if (java.util.Objects.equals(deviceId, currentDevice.get()) && deviceId != null) {
            try { result.complete(action.get()); }
            catch (Throwable error) { result.completeExceptionally(error); }
            return result;
        }
        boolean accepted = execute(deviceId, task, () -> {
            try { result.complete(action.get()); }
            catch (Throwable error) { result.completeExceptionally(error); }
        });
        if (!accepted) result.completeExceptionally(new RejectedExecutionException("device_queue_full"));
        return result;
    }

    /** 同设备恒定落在同一条跑道上——顺序保证就靠这一点。 */
    private int stripeOf(String deviceId) {
        if (deviceId == null) {
            return 0;
        }
        return Math.floorMod(deviceId.hashCode(), stripes.length);
    }

    @PreDestroy
    public void shutdown() {
        for (ExecutorService stripe : stripes) {
            stripe.shutdownNow();
        }
    }
}
