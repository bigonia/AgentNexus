package com.zwbd.agentnexus.sdui.app.external;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.app.artifact.AppArtifactService;
import com.zwbd.agentnexus.sdui.app.definition.AppDefinitionStore;
import com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore;
import com.zwbd.agentnexus.sdui.app.runtime.AppRunStore;
import com.zwbd.agentnexus.sdui.app.runtime.AppRuntimeService;
import org.junit.jupiter.api.*;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AppExternalServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AppExternalStore store = mock(AppExternalStore.class);
    private final AppRuntimeService runtime = mock(AppRuntimeService.class);
    private final AppRunStore runs = mock(AppRunStore.class);
    private final AppArtifactService artifacts = mock(AppArtifactService.class);
    private final AppExternalService service = new AppExternalService(store, mock(AppInstallationStore.class),
            mock(AppDefinitionStore.class), runtime, runs, artifacts, mapper);
    private final String credential = "apx_" + "a".repeat(43);
    private AppExternalStore.Grant grant;

    @BeforeEach void setup() {
        grant = new AppExternalStore.Grant("grant", "owner", "install", 1, mapper.valueToTree(List.of("publish")), false);
        when(store.resolve(eq("install"), anyString())).thenReturn(grant);
        GlobalContext.set(GlobalContext.KEY_USER_ID, "caller"); GlobalContext.set(GlobalContext.KEY_TRACE_ID, "trace");
    }
    @AfterEach void clear() { GlobalContext.clear(); }

    @Test void duplicateReceiptReturnsOriginalRunWithoutReadmission() {
        var input = mapper.createObjectNode();
        when(store.previous(grant, "request", "publish", input)).thenReturn(new AppExternalStore.Reservation("run", false));
        when(runtime.execute("app_run", Map.of("runId", "run"))).thenReturn(Map.of("runId", "run", "status", "succeeded"));
        var result = service.invoke("install", "publish", credential, "request", 1, input);
        assertEquals(Map.of("runId", "run", "status", "succeeded"), result);
        verify(runtime, never()).externalPlan(anyString(), anyString(), any());
        verify(runtime, never()).enqueuePrepared(anyString(), anyString());
        assertEquals("caller", GlobalContext.getUserId()); assertEquals("trace", GlobalContext.getString(GlobalContext.KEY_TRACE_ID));
    }

    @Test void newInvocationReservesBeforeQueueAdmissionAndRestoresCaller() {
        var input = mapper.createObjectNode();
        when(runtime.externalPlan("install", "publish", input)).thenReturn(new AppRuntimeService.ExternalPlan("operation", input));
        when(store.reserve(grant, "request", "publish", input, "operation", input)).thenReturn(new AppExternalStore.Reservation("run", true));
        when(runtime.execute("app_run", Map.of("runId", "run"))).thenReturn(Map.of("runId", "run"));
        service.invoke("install", "publish", credential, "request", 1, input);
        var order = inOrder(store, runtime);
        order.verify(store).reserve(grant, "request", "publish", input, "operation", input);
        order.verify(runtime).enqueuePrepared("owner", "run");
        assertEquals("caller", GlobalContext.getUserId());
    }

    @Test void unauthorizedEntryNeverReachesRuntime() {
        var error = assertThrows(OperationFailure.class, () -> service.invoke("install", "private", credential, "request", 1, mapper.createObjectNode()));
        assertEquals("entry_forbidden", error.code); verifyNoInteractions(runtime);
    }

    @Test void grantCannotReadAnotherGrantsRunOnTheSameInstallation() {
        when(runs.get("owner", "run")).thenReturn(new AppRunStore.Run("run", "install", "operation", mapper.createObjectNode(), "succeeded", mapper.createObjectNode(), null));
        when(runs.context("owner", "run")).thenReturn(mapper.valueToTree(Map.of("externalGrantId", "other", "externalEntry", "publish")));
        assertEquals("not_found", assertThrows(OperationFailure.class, () -> service.query("install", "run", credential)).code);
        verifyNoInteractions(runtime); assertEquals("caller", GlobalContext.getUserId());
    }

    @Test void audioAccessRequiresExplicitFileScopeEvenForOwnedArtifacts() {
        var input = mapper.valueToTree(Map.of("audio", Map.of("type", "audio", "artifactId", "owned")));
        assertEquals("artifact_forbidden", assertThrows(OperationFailure.class, () -> service.invoke("install", "publish", credential, "request", 1, input)).code);
        assertEquals("artifact_forbidden", assertThrows(OperationFailure.class, () -> service.upload("install", credential, "AAAA")).code);
        verifyNoInteractions(artifacts);
    }
}
