package com.zwbd.agentnexus.sdui.resource.device;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DeviceUiExecutorTest {
    @Test
    @SuppressWarnings("unchecked")
    void aTimedOutQueuedSelectionCannotRunLater() throws Exception {
        var tasks = mock(DeviceTaskExecutor.class);
        var tenant = mock(DeviceTenantScope.class);
        CompletableFuture<Object> future = mock(CompletableFuture.class);
        when(future.get(60, TimeUnit.SECONDS)).thenThrow(new TimeoutException());
        AtomicReference<Supplier<Object>> queued = new AtomicReference<>();
        when(tasks.submit(eq("device"), eq("device.ui"), any())).thenAnswer(call -> {
            queued.set(call.getArgument(2)); return future;
        });
        when(tenant.callWith(eq("device"), any())).thenAnswer(call -> ((Supplier<?>) call.getArgument(1)).get());
        Supplier<Object> selection = mock(Supplier.class);
        var executor = new DeviceUiExecutor(tasks, tenant);
        assertThrows(IllegalStateException.class, () -> executor.execute("device", selection));
        assertThrows(IllegalStateException.class, () -> queued.get().get());
        verifyNoInteractions(selection);
        verify(future).cancel(false);
    }
}
