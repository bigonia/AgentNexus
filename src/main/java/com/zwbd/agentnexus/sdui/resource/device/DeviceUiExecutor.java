package com.zwbd.agentnexus.sdui.resource.device;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Device UI management shares the device command lane with ordinary business operations. */
@Component
@RequiredArgsConstructor
public class DeviceUiExecutor {
    private final DeviceTaskExecutor tasks;
    private final DeviceTenantScope tenant;

    public <T> T execute(String deviceId, Supplier<T> work) {
        String owner = GlobalContext.getUserId();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        var cancelled = new java.util.concurrent.atomic.AtomicBoolean();
        var pending = tasks.submit(deviceId, "device.ui", () -> tenant.callWith(deviceId, () -> {
                if (cancelled.get() || System.nanoTime() >= deadline) throw new IllegalStateException("界面操作排队已超时，未执行");
                if (!Objects.equals(owner, GlobalContext.getUserId())) throw new IllegalStateException("设备归属已变化");
                return work.get();
            }));
        try {
            return pending.get(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            cancelled.set(true); pending.cancel(false);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("界面操作已中断，请查询设备状态", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException cause) throw cause;
            throw new IllegalStateException("界面操作失败", e.getCause());
        } catch (java.util.concurrent.TimeoutException e) {
            cancelled.set(true); pending.cancel(false);
            throw new IllegalStateException("界面操作超时，请查询设备状态", e);
        }
    }
}
