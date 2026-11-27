package com.zwbd.agentnexus.sdui.v2.session;

import com.zwbd.agentnexus.sdui.device.contract.DevicePresencePort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DevicePresenceServiceTest {

    private static final String DEVICE_ID = "device-1";

    private DevicePresencePort devicePresence;
    private ClaimCodePresenter claimCodePresenter;
    private DevicePresenceService presence;

    @BeforeEach
    void setUp() {
        devicePresence = mock(DevicePresencePort.class);
        claimCodePresenter = mock(ClaimCodePresenter.class);
        presence = new DevicePresenceService(devicePresence, claimCodePresenter);
    }

    @Test
    void firstV2ConnectionReconcilesAndDelegatesPresenceToDeviceDomain() {
        presence.markConnected(DEVICE_ID, "session-1", "127.0.0.1");

        verify(devicePresence).markAllOffline();
        verify(devicePresence).markConnected(DEVICE_ID, "session-1", "127.0.0.1");
    }

    @Test
    void startupReconciliationRunsOnlyOnceBeforeConnectionsAreRecorded() {
        presence.markConnected(DEVICE_ID, "session-1", null);
        presence.markAllOfflineAfterPlatformRestart();
        presence.markConnected(DEVICE_ID, "session-2", null);

        verify(devicePresence).markAllOffline();
        verify(devicePresence).markConnected(DEVICE_ID, "session-1", null);
        verify(devicePresence).markConnected(DEVICE_ID, "session-2", null);
    }

    @Test
    void readyUnclaimedDevicePublishesClaimCodeView() {
        when(devicePresence.ensureClaimCodeIfUnclaimed(DEVICE_ID)).thenReturn(Optional.of("ABC123"));

        assertTrue(presence.showClaimCodeIfUnclaimed(DEVICE_ID));

        verify(claimCodePresenter).show(DEVICE_ID, "ABC123");
        verify(devicePresence).ensureClaimCodeIfUnclaimed(DEVICE_ID);
    }

    @Test
    void claimedDeviceDoesNotPublishClaimCodeView() {
        assertFalse(presence.showClaimCodeIfUnclaimed(DEVICE_ID));

        verify(claimCodePresenter, never()).show(DEVICE_ID, "ABC123");
        verify(devicePresence).ensureClaimCodeIfUnclaimed(DEVICE_ID);
    }

    @Test
    void platformRestartClearsPersistedOnlineStatus() {
        when(devicePresence.markAllOffline()).thenReturn(2);

        presence.markAllOfflineAfterPlatformRestart();

        verify(devicePresence).markAllOffline();
    }
}
