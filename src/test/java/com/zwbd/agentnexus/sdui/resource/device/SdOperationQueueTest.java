package com.zwbd.agentnexus.sdui.resource.device;

import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.assertj.core.api.Assertions.*;

class SdOperationQueueTest {
    @Test void waitsForWholeTransferAndContinuesAfterFailure() throws Exception {
        SdOperationQueue queue = new SdOperationQueue();
        try {
            var transfer = new CompletableFuture<String>();
            var started = new CountDownLatch(1);
            var deletionStarted = new AtomicBoolean();
            var first = queue.submit("device", () -> { started.countDown();return transfer; });
            assertThat(started.await(2,TimeUnit.SECONDS)).isTrue();
            var deletion = queue.submit("device", () -> { deletionStarted.set(true);return CompletableFuture.completedFuture("deleted"); });
            assertThat(deletionStarted.get()).isFalse();
            var otherDevice = queue.submit("other", () -> CompletableFuture.completedFuture("independent"));
            assertThat(otherDevice.get(2,TimeUnit.SECONDS)).isEqualTo("independent");
            transfer.completeExceptionally(new IllegalStateException("failed"));
            assertThat(first.isCompletedExceptionally()).isTrue();
            assertThat(deletion.get(2,TimeUnit.SECONDS)).isEqualTo("deleted");
        } finally { queue.close(); }
    }
}
