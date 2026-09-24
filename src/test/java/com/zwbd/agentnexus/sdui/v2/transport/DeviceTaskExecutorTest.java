package com.zwbd.agentnexus.sdui.v2.transport;

import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 锁住 {@link DeviceTaskExecutor} 的两条设计契约——这两条在端到端对拍里跑不到，
 * 却是它替换"直接在设备读线程上做续接"的全部理由：
 *
 * <ul>
 *   <li>同设备串行：续接不限次数但必须按顺序接上同一次业务流程（R14）；</li>
 *   <li>队列满如实拒绝：不阻塞调用方（调用方是设备读线程），也不退回调用方线程执行。</li>
 * </ul>
 */
class DeviceTaskExecutorTest {

    private DeviceTaskExecutor executor;

    @AfterEach
    void tearDown() {
        if (executor != null) {
            executor.shutdown();
        }
    }

    @Test
    void sameDeviceRunsTasksSeriallyOnOneStripeThread() throws Exception {
        executor = new DeviceTaskExecutor(properties(4, 16));

        int taskCount = 8;
        CountDownLatch done = new CountDownLatch(taskCount);
        AtomicInteger running = new AtomicInteger();
        AtomicInteger maxRunning = new AtomicInteger();
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        Set<String> threadNames = Collections.synchronizedSet(new HashSet<>());

        for (int index = 0; index < taskCount; index++) {
            final int sequence = index;
            boolean accepted = executor.execute("dev-serial", "task-" + sequence, () -> {
                maxRunning.accumulateAndGet(running.incrementAndGet(), Math::max);
                threadNames.add(Thread.currentThread().getName());
                order.add("task-" + sequence);
                try {
                    Thread.sleep(5L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                running.decrementAndGet();
                done.countDown();
            });
            assertTrue(accepted, "队列未满时任务必须被接受");
        }

        assertTrue(done.await(10, TimeUnit.SECONDS), "所有任务应在超时前执行完");
        assertEquals(1, maxRunning.get(), "同设备的任务不允许并发");
        assertEquals(1, threadNames.size(), "同设备的任务必须固定落在同一条跑道线程上");

        List<String> expected = new ArrayList<>();
        for (int index = 0; index < taskCount; index++) {
            expected.add("task-" + index);
        }
        assertEquals(expected, order, "同设备的任务必须按提交顺序执行");
    }

    @Test
    void fullQueueIsRejectedWithoutBlockingTheCaller() throws Exception {
        executor = new DeviceTaskExecutor(properties(1, 1));

        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        assertTrue(executor.execute("dev-full", "blocker", () -> {
            started.countDown();
            awaitQuietly(release);
        }), "占住跑道线程的任务应被接受");
        assertTrue(started.await(5, TimeUnit.SECONDS), "跑道线程应已经开始执行");

        assertTrue(executor.execute("dev-full", "queued", () -> { }), "队列深度为 1，还能排一个");

        long before = System.nanoTime();
        boolean rejected = executor.execute("dev-full", "overflow", () -> { });
        long elapsedMs = (System.nanoTime() - before) / 1_000_000L;

        assertFalse(rejected, "队列已满时必须如实返回 false，而不是排队等待");
        assertTrue(elapsedMs < 1_000L, "拒绝路径不允许阻塞调用方，实际耗时 " + elapsedMs + "ms");

        release.countDown();
    }

    @Test
    void failingTaskDoesNotStopTheStripe() throws Exception {
        executor = new DeviceTaskExecutor(properties(1, 8));

        CountDownLatch followUpRan = new CountDownLatch(1);
        assertTrue(executor.execute("dev-error", "boom", () -> {
            throw new IllegalStateException("故意抛出的异常");
        }));
        assertTrue(executor.execute("dev-error", "follow-up", followUpRan::countDown));

        assertTrue(followUpRan.await(5, TimeUnit.SECONDS),
                "单个任务抛异常不应让同跑道的后续任务停摆");
    }

    @Test
    void blankInputsAreHandledWithoutThrowing() {
        executor = new DeviceTaskExecutor(properties(4, 4));

        assertFalse(executor.execute("dev-x", "null-action", null), "空动作直接拒绝");

        CountDownLatch ran = new CountDownLatch(1);
        assertTrue(executor.execute(null, "null-device", ran::countDown),
                "deviceId 为空时落到 0 号跑道而不是抛异常");
        assertTrue(awaitQuietly(ran, 5, TimeUnit.SECONDS), "落在 0 号跑道的任务应被执行");
    }

    private static V2ProtocolProperties properties(int stripes, int queueDepth) {
        V2ProtocolProperties properties = new V2ProtocolProperties();
        properties.setDeviceTaskStripes(stripes);
        properties.setDeviceTaskQueueDepth(queueDepth);
        return properties;
    }

    private static void awaitQuietly(CountDownLatch latch) {
        awaitQuietly(latch, 5, TimeUnit.SECONDS);
    }

    private static boolean awaitQuietly(CountDownLatch latch, long timeout, TimeUnit unit) {
        try {
            return latch.await(timeout, unit);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
