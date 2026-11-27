package com.zwbd.agentnexus.sdui.device.persistence;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JpaDeviceManagementStoreTest {

    @Test
    void updatesOnlyTenantOwnedDeviceAndReturnsProfile() {
        SduiDeviceRepository repository = mock(SduiDeviceRepository.class);
        SduiDevice entity = device("alice");
        when(repository.findByIdForUpdate("dev-1")).thenReturn(Optional.of(entity));
        when(repository.save(any(SduiDevice.class))).thenAnswer(invocation -> invocation.getArgument(0));
        JpaDeviceManagementStore store = new JpaDeviceManagementStore(repository);

        var profile = store.updateOwned("alice", "dev-1", "  Kitchen  ", "  shelf  ");

        assertEquals("Kitchen", profile.name());
        assertEquals("shelf", profile.notes());
        verify(repository).save(entity);
    }

    @Test
    void rejectsForeignDeviceWithoutChangingIt() {
        SduiDeviceRepository repository = mock(SduiDeviceRepository.class);
        when(repository.findByIdForUpdate("dev-1")).thenReturn(Optional.of(device("alice")));
        JpaDeviceManagementStore store = new JpaDeviceManagementStore(repository);

        assertThrows(IllegalArgumentException.class,
                () -> store.updateOwned("bob", "dev-1", "changed", null));
    }

    @Test
    void forgettingOwnedDeviceDeletesIdentityInsteadOfPersistingUnclaimedRecord() {
        SduiDeviceRepository repository = mock(SduiDeviceRepository.class);
        SduiDevice entity = device("alice");
        when(repository.findByIdForUpdate("dev-1")).thenReturn(Optional.of(entity));
        new JpaDeviceManagementStore(repository).forgetOwned("alice", "dev-1");
        verify(repository).delete(entity);
        verify(repository).flush();
    }

    private static SduiDevice device(String owner) {
        SduiDevice device = new SduiDevice();
        device.setDeviceId("dev-1");
        device.setOwnerUserId(owner);
        device.setName("Original");
        return device;
    }
}
