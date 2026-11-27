package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.sdui.device.contract.DeviceRuntimePort;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceManagementStore;
import com.zwbd.agentnexus.sdui.device.contract.DeviceForgottenEvent;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTelemetryStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SduiDeviceServiceTest {

    private DeviceManagementStore devices;
    private ApplicationEventPublisher events;
    private DeviceTelemetryStore telemetry;
    private ClaimService claims;
    private SduiDeviceService service;

    @BeforeEach
    void setUp() {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "alice");
        devices = mock(DeviceManagementStore.class);
        telemetry = mock(DeviceTelemetryStore.class);
        events = mock(ApplicationEventPublisher.class);
        claims = mock(ClaimService.class);
        service = new SduiDeviceService(
                claims,
                mock(DeviceRuntimePort.class),
                events,
                devices,
                telemetry, mock(org.springframework.jdbc.core.JdbcTemplate.class));
    }

    @AfterEach
    void tearDown() {
        GlobalContext.clear();
    }

    @Test
    void deletePublishesRuntimeCleanupOnlyAsACommitBoundEvent() {
        service.deleteDevice("device-alice");

        verify(devices).forgetOwned("alice", "device-alice");
        verify(telemetry).deleteForDevice("device-alice");
        verify(events).publishEvent(new DeviceForgottenEvent("device-alice"));
    }

    @Test
    void claimUsesCurrentUserAndReturnsPersistedDevice() {
        var profile = mock(com.zwbd.agentnexus.sdui.device.model.DeviceProfile.class);
        when(profile.deviceId()).thenReturn("device-1");
        when(claims.claimByCode("ABC123", null, "alice")).thenReturn(profile);

        org.junit.jupiter.api.Assertions.assertSame(profile, service.claimByCode("ABC123", null));
        verify(claims).claimByCode("ABC123", null, "alice");
    }
}
