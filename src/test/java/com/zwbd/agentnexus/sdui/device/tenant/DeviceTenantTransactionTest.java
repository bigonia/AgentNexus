package com.zwbd.agentnexus.sdui.device.tenant;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceOwnershipQuery;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.TransactionDefinition;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeviceTenantTransactionTest {

    @AfterEach
    void clearTenant() {
        GlobalContext.clear();
    }

    @Test
    void installsDeviceOwnerBeforeTransactionBeginsAndRestoresPreviousTenant() {
        DeviceOwnershipQuery ownership = mock(DeviceOwnershipQuery.class);
        when(ownership.findOwnership("dev-1"))
                .thenReturn(Optional.of(new DeviceOwnershipQuery.DeviceOwnership("owner-1")));
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        TransactionStatus status = mock(TransactionStatus.class);
        AtomicReference<String> tenantAtBegin = new AtomicReference<>();
        AtomicReference<Boolean> readOnlyAtBegin = new AtomicReference<>();
        when(transactions.getTransaction(any(TransactionDefinition.class))).thenAnswer(invocation -> {
            tenantAtBegin.set(GlobalContext.getUserId());
            readOnlyAtBegin.set(invocation.<TransactionDefinition>getArgument(0).isReadOnly());
            return status;
        });
        GlobalContext.set(GlobalContext.KEY_USER_ID, "caller-1");

        DeviceTenantTransaction boundary = new DeviceTenantTransaction(
                new DeviceTenantContext(ownership), transactions);
        String result = boundary.execute("dev-1", GlobalContext::getUserId);

        assertEquals("owner-1", tenantAtBegin.get());
        assertFalse(readOnlyAtBegin.get());
        assertEquals("owner-1", result);
        assertEquals("caller-1", GlobalContext.getUserId());
        assertEquals("owner-1", boundary.executeReadOnly("dev-1", GlobalContext::getUserId));
        assertTrue(readOnlyAtBegin.get());
        assertEquals("caller-1", GlobalContext.getUserId());
        verify(transactions, times(2)).commit(status);
    }
}
