package com.zwbd.agentnexus.sdui.app.runtime;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class AppRunQueueTest {

    @Test
    void serializesRunsPerInstallation() throws Exception {
        var queue = new AppRunQueue();
        var firstStarted = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var firstDone = new AtomicBoolean(false);
        var secondRanBeforeFirst = new AtomicBoolean(false);

        assertTrue(queue.enqueue("inst-1", "first", () -> {
            firstStarted.countDown();
            try { releaseFirst.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            firstDone.set(true);
        }));
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS), "first task must start");

        assertTrue(queue.enqueue("inst-1", "second", () -> {
            if (!firstDone.get()) secondRanBeforeFirst.set(true);
        }));
        releaseFirst.countDown();
        Thread.sleep(200);
        assertFalse(secondRanBeforeFirst.get(), "second must not run before first finishes");
        queue.shutdown();
    }

    @Test
    void differentInstallationsRunInParallel() throws Exception {
        var queue = new AppRunQueue();
        var firstStarted = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        queue.enqueue("inst-1", "block", () -> {
            firstStarted.countDown();
            try { releaseFirst.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        });
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS));

        var otherStarted = new CountDownLatch(1);
        assertTrue(queue.enqueue("inst-2", "other", otherStarted::countDown));
        assertTrue(otherStarted.await(5, TimeUnit.SECONDS), "another installation must not be blocked");
        releaseFirst.countDown();
        queue.shutdown();
    }

    @Test
    void enforcesPerInstallationCap() throws Exception {
        var queue = new AppRunQueue();
        var release = new CountDownLatch(1);
        assertTrue(queue.enqueue("inst-1", "block", () -> {
            try { release.await(5, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }));
        int accepted = 0;
        for (int i = 0; i < 200; i++) if (queue.enqueue("inst-1", "t" + i, () -> { })) accepted++;
        assertTrue(accepted < 64, "cap must reject beyond 64 in-flight, accepted=" + accepted);
        release.countDown();
        queue.shutdown();
    }

    @Test
    void nullActionIsRejected() {
        var queue = new AppRunQueue();
        assertFalse(queue.enqueue("inst-1", "null", null));
        queue.shutdown();
    }
}
