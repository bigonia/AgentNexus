package com.zwbd.agentnexus.sdui.device.tenant;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceOwnershipQuery;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DeviceTenantContextTest {

    private final DeviceOwnershipQuery ownership = mock(DeviceOwnershipQuery.class);
    private final DeviceTenantContext context = new DeviceTenantContext(ownership);

    @AfterEach
    void clearContext() {
        GlobalContext.clear();
    }

    @Test
    void unknownOrUnclaimedDeviceUsesDefaultTenant() {
        when(ownership.findOwnership("missing")).thenReturn(Optional.empty());
        when(ownership.findOwnership("unclaimed"))
                .thenReturn(Optional.of(new DeviceOwnershipQuery.DeviceOwnership("")));

        assertEquals(GlobalContext.DEFAULT_USER_ID, context.ownerOf("missing"));
        assertEquals(GlobalContext.DEFAULT_USER_ID, context.ownerOf("unclaimed"));
        assertEquals(GlobalContext.DEFAULT_USER_ID, context.ownerOf(" "));
    }

    @Test
    void callWithUsesDeviceOwnerAndRestoresPreviousTenant() {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "http-user");
        when(ownership.findOwnership("device-1"))
                .thenReturn(Optional.of(new DeviceOwnershipQuery.DeviceOwnership("device-owner")));
        AtomicReference<String> observed = new AtomicReference<>();

        context.runWith("device-1", () -> observed.set(GlobalContext.getUserId()));

        assertEquals("device-owner", observed.get());
        assertEquals("http-user", GlobalContext.getUserId());
    }

    @Test
    void callWithRestoresContextWhenActionThrows() {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "http-user");
        when(ownership.findOwnership("device-1"))
                .thenReturn(Optional.of(new DeviceOwnershipQuery.DeviceOwnership("device-owner")));

        assertThrows(IllegalStateException.class, () -> context.callWith("device-1", () -> {
            assertEquals("device-owner", GlobalContext.getUserId());
            throw new IllegalStateException("expected");
        }));

        assertEquals("http-user", GlobalContext.getUserId());
    }
}
