package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.sdui.device.service.UnclaimedDeviceRegistry;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class JpaDevicePresenceServiceTest {
    private final SduiDeviceRepository devices = mock(SduiDeviceRepository.class);
    private final DeviceConnectionLogRepository logs = mock(DeviceConnectionLogRepository.class);
    private final UnclaimedDeviceRegistry registry = new UnclaimedDeviceRegistry(mock(org.springframework.jdbc.core.JdbcTemplate.class));
    private final JpaDevicePresenceService service = new JpaDevicePresenceService(devices, logs, registry);

    @Test
    void unclaimedConnectionAndCodeNeverCreateDatabaseRecords() {
        when(devices.findByIdForUpdate("dev")).thenReturn(Optional.empty());
        service.markConnected("dev", "session", "127.0.0.1");
        assertEquals(1, registry.list().size());
        assertTrue(service.ensureClaimCodeIfUnclaimed("dev").isPresent());
        verify(devices, never()).saveAndFlush(any());
        verifyNoInteractions(logs);
        service.markDisconnected("dev", "session", "closed");
        assertTrue(registry.list().isEmpty());
        assertTrue(service.ensureClaimCodeIfUnclaimed("dev").isEmpty());
        verifyNoInteractions(logs);
    }
}
