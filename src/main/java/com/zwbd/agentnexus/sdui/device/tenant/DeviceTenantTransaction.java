package com.zwbd.agentnexus.sdui.device.tenant;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantTransactions;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/** Opens tenant-scoped transactions only after resolving and installing the device owner context. */
@Component
public class DeviceTenantTransaction implements DeviceTenantTransactions {

    private final DeviceTenantScope tenant;
    private final TransactionTemplate transactions;
    private final TransactionTemplate readOnlyTransactions;

    public DeviceTenantTransaction(DeviceTenantScope tenant, PlatformTransactionManager manager) {
        this.tenant = tenant;
        this.transactions = new TransactionTemplate(manager);
        this.readOnlyTransactions = new TransactionTemplate(manager);
        this.readOnlyTransactions.setReadOnly(true);
    }

    public <T> T execute(String deviceId, Supplier<T> work) {
        return tenant.callWith(deviceId, () -> transactions.execute(status -> work.get()));
    }

    public <T> T executeReadOnly(String deviceId, Supplier<T> work) {
        return tenant.callWith(deviceId, () -> readOnlyTransactions.execute(status -> work.get()));
    }

    public void execute(String deviceId, Runnable work) {
        execute(deviceId, () -> {
            work.run();
            return null;
        });
    }
}
