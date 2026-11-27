package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeviceService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.security.PlatformUserService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WorkflowExternalEnableTest {
    @Mock WorkflowV2Store store;
    @Mock WorkflowProcessingStore processing;
    @Mock WorkflowAppStore apps;
    @Mock WorkflowV2Protocol protocol;
    @Mock AgentDeviceService devices;
    @Mock CapabilityQueryService capabilities;
    @Mock PlatformUserService users;
    @Spy @InjectMocks WorkflowV2Runtime runtime;

    @AfterEach
    void clear() { GlobalContext.clear(); }

    @Test
    void externalEnablePersistsFrozenApplicationWithoutOpeningTerminalPage() throws Exception {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "owner");
        var definition = new WorkflowV2Store.Definition("external-app", 1, new ObjectMapper().readTree("""
                {"devices":{"local":"device"},"trigger":{"type":"external"}}
                """));
        when(store.require("external-app")).thenReturn(definition);
        when(users.require("owner")).thenReturn(new PlatformUserService.UserView(
                "owner", "Owner", true, null, null, null, false, 1, 1));
        when(devices.ownsDevice("device")).thenReturn(true);
        when(protocol.review(definition.definition())).thenReturn(Map.of("ok", true));
        doReturn(Map.of("enabled", true)).when(runtime).status("external-app");

        runtime.enable("external-app", 1);

        verify(apps).install(eq(definition), eq("device"), anyString());
        verify(runtime, never()).open(anyString());
        verifyNoInteractions(capabilities);
    }
}
