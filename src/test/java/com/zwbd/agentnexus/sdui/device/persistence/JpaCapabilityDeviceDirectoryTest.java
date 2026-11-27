package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilityDeviceDirectory.DeviceSummary;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JpaCapabilityDeviceDirectoryTest {

    @Test
    void returnsOnlyRequestedOwnerDeviceSummaries() {
        SduiDeviceRepository devices = mock(SduiDeviceRepository.class);
        SduiDevice device = new SduiDevice();
        device.setDeviceId("device-1");
        device.setOwnerUserId("alice");
        when(devices.findByOwnerUserId("alice")).thenReturn(List.of(device));
        when(devices.findById("device-1")).thenReturn(Optional.of(device));
        JpaCapabilityDeviceDirectory directory = new JpaCapabilityDeviceDirectory(devices);

        assertThat(directory.findOwnedBy("alice")).containsExactly(new DeviceSummary("device-1"));
        assertThat(directory.findOwned("alice", "device-1")).contains(new DeviceSummary("device-1"));
        assertThat(directory.findOwned("bob", "device-1")).isEmpty();
    }
}
