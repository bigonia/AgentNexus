package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.security.PlatformUserService;
import com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WorkflowButtonDeduplicationTest {
    @Test
    @SuppressWarnings("unchecked")
    void duplicateOrdinaryButtonReportsCreateOnlyOneRun() throws Exception {
        var mapper = new ObjectMapper();
        var store = mock(WorkflowV2Store.class);
        var protocol = mock(WorkflowV2Protocol.class);
        var users = mock(PlatformUserService.class, RETURNS_DEEP_STUBS);
        var processing = mock(WorkflowProcessingStore.class);
        var connections = mock(DeviceConnectionRegistry.class);
        var views = mock(SectionViewResolver.class);
        var initialized = new WorkflowV2Runtime(store, processing, null, null, connections, protocol, null,
                mapper, null, null, null, users, null, null, null, null, views);
        var definition = new WorkflowV2Store.Definition("dice", 1, mapper.readTree("""
                {"trigger":{"type":"device_event","event":"button.a.short_press"},"devices":{},"actions":[]}
                """));
        var callerType = Class.forName(WorkflowV2Runtime.class.getName() + "$Caller");
        var callerConstructor = callerType.getDeclaredConstructors()[0];
        callerConstructor.setAccessible(true);
        var caller = callerConstructor.newInstance("owner", "login:owner", null);
        var activationType = Class.forName(WorkflowV2Runtime.class.getName() + "$Activation");
        var constructor = activationType.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        var activation = constructor.newInstance(definition, caller, "device", 7L, "wf2_button", "page",
                Map.of(), Map.of(), Map.of(), new HashMap<String, Long>());
        ((Map<String, Object>) ReflectionTestUtils.getField(initialized, "enabled")).put("dice", activation);
        when(connections.isCurrent("device", 7L)).thenReturn(true);
        when(views.currentSceneId("device")).thenReturn(Optional.of("page"));
        when(users.require("owner").enabled()).thenReturn(true);
        when(protocol.review(definition.definition())).thenReturn(Map.of("ok", true));
        when(processing.waiting("dice")).thenReturn(true);
        when(store.findRequest(anyString(), anyString())).thenReturn(null);
        when(store.createRun(eq("dice"), eq(1), anyString(), any())).thenReturn("one");
        when(store.run("one")).thenReturn(mapper.readTree("{\"runId\":\"one\"}"));
        try {
            initialized.handleReport("device", "wf2_button");
            initialized.handleReport("device", "wf2_button");
            verify(store, timeout(2000)).event(anyString(), eq("dice"), eq("device"), eq("ignored"), contains("防抖"), isNull());
            verify(store, times(1)).createRun(eq("dice"), eq(1), anyString(), any());
        } finally { initialized.close(); GlobalContext.clear(); }
    }
}
