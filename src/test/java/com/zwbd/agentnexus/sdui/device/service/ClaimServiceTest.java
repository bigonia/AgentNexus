package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.sdui.device.contract.DeviceManagementStore;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ClaimServiceTest {
    private final DeviceManagementStore devices = mock(DeviceManagementStore.class);
    private final UnclaimedDeviceRegistry registry = new UnclaimedDeviceRegistry(mock(org.springframework.jdbc.core.JdbcTemplate.class));
    private final ClaimService service = new ClaimService(devices, registry,
            mock(com.zwbd.agentnexus.security.PlatformUserService.class),
            mock(org.springframework.jdbc.core.JdbcTemplate.class),
            mock(org.springframework.transaction.PlatformTransactionManager.class),
            mock(com.zwbd.agentnexus.sdui.device.persistence.SduiDeviceRepository.class));

    @Test
    void disconnectedDeviceCannotBeClaimedAndOldDisconnectCannotRemoveNewConnection() {
        registry.connected("dev", "old");
        String oldCode = registry.claimCode("dev").orElseThrow();
        registry.connected("dev", "new");
        registry.disconnected("dev", "old");
        assertEquals(1, registry.list().size());
        registry.disconnected("dev", "new");
        assertThrows(IllegalArgumentException.class, () -> service.claimByCode(oldCode, null, "alice"));
        verifyNoInteractions(devices);
    }

    @Test
    void failedPersistenceKeepsClaimAvailableAndSuccessRemovesIt() {
        registry.connected("dev", "session");
        String code = registry.claimCode("dev").orElseThrow();
        when(devices.createClaimed(any(), eq("alice"), isNull()))
                .thenThrow(new IllegalStateException("database unavailable"))
                .thenAnswer(call -> call.getArgument(0));
        assertThrows(IllegalStateException.class, () -> service.claimByCode(code, null, "alice"));
        assertEquals(1, registry.list().size());
        service.claimByCode(code.toLowerCase(), null, "alice");
        assertTrue(registry.list().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> service.claimByCode(code, null, "bob"));
        verify(devices, times(2)).createClaimed(any(), eq("alice"), isNull());
    }

    @Test
    void invalidCodeNeverWritesIdentity() {
        registry.connected("dev", "session");
        assertThrows(IllegalArgumentException.class, () -> service.claimByCode("000000", null, "alice"));
        verifyNoInteractions(devices);
    }
}
