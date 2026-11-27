package com.zwbd.agentnexus.sdui.v2.device;

import com.zwbd.agentnexus.sdui.device.contract.DeviceForgottenEvent;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaStreamAssembler;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.system.SystemCommandService;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class V2DeviceRuntimeAdapterTest {

    private static final String DEVICE_ID = "device-1";

    private BusinessConfigService businessConfigs;
    private PrimaryViewPublisher primaryViews;
    private DeviceConnectionRegistry connections;
    private CapabilityRegistryV2 capabilities;
    private SchemaStreamAssembler schemaStreams;
    private SystemCommandService systemCommands;
    private DeviceSender sender;
    private V2DeviceRuntimeAdapter adapter;

    @BeforeEach
    void setUp() {
        businessConfigs = mock(BusinessConfigService.class);
        primaryViews = mock(PrimaryViewPublisher.class);
        connections = mock(DeviceConnectionRegistry.class);
        capabilities = mock(CapabilityRegistryV2.class);
        schemaStreams = mock(SchemaStreamAssembler.class);
        systemCommands = mock(SystemCommandService.class);
        sender = mock(DeviceSender.class);
        adapter = new V2DeviceRuntimeAdapter(businessConfigs, primaryViews, connections,
                capabilities, schemaStreams, systemCommands, sender);
    }

    @Test
    void claimCompletionPublishesV2OwnedSuccessView() {
        adapter.onClaimed(DEVICE_ID);

        ArgumentCaptor<Map<String, Object>> section = ArgumentCaptor.forClass(Map.class);
        verify(primaryViews).publishSection(eq(DEVICE_ID), section.capture());
        assertEquals("claimed_success", section.getValue().get("sectionId"));
    }

    @Test
    void committedDeviceForgetEventClearsRuntimeAndDisconnectsItsSession() {
        adapter.onDeviceForgotten(new DeviceForgottenEvent(DEVICE_ID));

        verify(businessConfigs).forget(DEVICE_ID);
        verify(capabilities).forgetDevice(DEVICE_ID);
        verify(schemaStreams).clear(DEVICE_ID);
        verify(systemCommands).forgetDevice(DEVICE_ID);
        verify(sender).forgetDevice(DEVICE_ID);
        verify(connections).disconnect(DEVICE_ID);
    }
}
