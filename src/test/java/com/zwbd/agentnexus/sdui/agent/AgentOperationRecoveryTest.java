package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.security.AgentTokenService;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AgentOperationRecoveryTest {
    @Test
    void anotherProcessReadsUnconfirmedAdmissionWithoutReplayingPhysicalWork() throws Exception {
        var store = mock(AgentOperationStore.class);
        var tokens = mock(AgentTokenService.class);
        var saved = new AtomicReference<AgentOperationStore.Stored>();
        when(store.find(anyString(), anyString(), anyBoolean())).thenAnswer(call -> saved.get());
        when(store.same(anyMap(), anyMap())).thenAnswer(call -> call.getArgument(0).equals(call.getArgument(1)));
        when(store.reserve(anyString(), anyString(), anyString(), anyString(), anyMap(), anyMap())).thenAnswer(call -> {
            saved.set(new AgentOperationStore.Stored(call.getArgument(3), call.getArgument(4), call.getArgument(5)));
            return true;
        });
        doAnswer(call -> {
            var previous = saved.get();
            saved.set(new AgentOperationStore.Stored(previous.name(), previous.arguments(), call.getArgument(1)));
            return null;
        }).when(store).finish(anyString(), anyMap());
        var first = new AgentPresentationOperations(tokens, store);
        var restarted = new AgentPresentationOperations(tokens, store);
        var release = new CountDownLatch(1);
        var entered = new CountDownLatch(1);
        GlobalContext.set(GlobalContext.KEY_USER_ID, "owner");
        try {
            var args = Map.<String, Object>of("requestId", "same-request", "deviceId", "device");
            var result = first.submit("show", args, operation -> {
                entered.countDown();
                try { release.await(3, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return Map.of("ok", true);
            });
            assertThat(entered.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(restarted.get((String) result.get("operationId"))).containsEntry("state", "unknown");
            assertThat(restarted.submit("show", args, operation -> {
                throw new AssertionError("must not repeat physical action");
            })).containsEntry("state", "unknown");
            assertThatThrownBy(() -> restarted.submit("other", args, operation -> Map.of("ok", true)))
                    .isInstanceOf(IllegalArgumentException.class);
            release.countDown();
            verify(store, timeout(2000)).finish(anyString(), anyMap());
            assertThat(restarted.findRequest("same-request")).containsEntry("state", "succeeded");
        } finally {
            release.countDown(); first.close(); restarted.close(); GlobalContext.clear();
        }
    }
}
