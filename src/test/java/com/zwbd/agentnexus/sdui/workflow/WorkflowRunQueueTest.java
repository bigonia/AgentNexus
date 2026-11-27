package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.security.PlatformUserService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.*;
import org.mockito.junit.jupiter.MockitoExtension;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class WorkflowRunQueueTest {
    @Mock WorkflowV2Store store;
    @Mock WorkflowProcessingStore processing;
    @Mock WorkflowV2Protocol protocol;
    @Mock PlatformUserService users;
    @Spy ObjectMapper mapper = new ObjectMapper();
    @InjectMocks WorkflowV2Runtime runtime;

    @Test void repeatedTriggersQueueInOrderAndPreserveOwner() throws Exception {
        GlobalContext.set(GlobalContext.KEY_USER_ID,"owner");
        try {
            var definition = new WorkflowV2Store.Definition("workflow",1,mapper.readTree("""
                    {"devices":{},"trigger":{"type":"external"},"actions":[]}
                    """));
            when(store.require("workflow")).thenReturn(definition);
            when(store.findRequest(eq("workflow"),anyString())).thenReturn(null);
            when(users.require("owner")).thenReturn(new PlatformUserService.UserView("owner","Owner",true,null,null,null,false,0,1));
            when(protocol.review(definition.definition())).thenReturn(Map.of("ok",true));
            when(processing.waiting("workflow")).thenReturn(true);
            when(store.createRun(eq("workflow"),eq(1),anyString(),any())).thenReturn("one","two");
            var queued = mapper.readTree("{\"state\":\"queued\"}");
            when(store.run(anyString())).thenReturn(queued);
            List<String> finished = new CopyOnWriteArrayList<>();
            CountDownLatch complete = new CountDownLatch(2);
            doAnswer(call -> {
                assertThat(GlobalContext.getUserId()).isEqualTo("owner");
                if (mapper.valueToTree(call.getArgument(1)).path("state").asText().equals("succeeded")) {
                    finished.add(call.getArgument(0));complete.countDown();
                }
                return null;
            }).when(store).updateRun(anyString(),any());
            runtime.run("workflow",1,"first",mapper.createObjectNode());
            runtime.run("workflow",1,"second",mapper.createObjectNode());
            verify(store,never()).updateRun(anyString(),any());
            when(processing.waiting("workflow")).thenReturn(false);
            runtime.drainRunQueues();
            assertThat(complete.await(3,TimeUnit.SECONDS)).isTrue();
            assertThat(finished).containsExactly("one","two");
        } finally { runtime.close();GlobalContext.clear(); }
    }
}
