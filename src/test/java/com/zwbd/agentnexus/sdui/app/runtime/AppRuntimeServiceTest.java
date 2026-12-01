package com.zwbd.agentnexus.sdui.app.runtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.app.definition.AppDefinitionStore;
import com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore;
import com.zwbd.agentnexus.sdui.workflow.WorkflowV2Actions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AppRuntimeServiceTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private AppDefinitionStore definitions;
    private AppInstallationStore installations;
    private AppRunStore runs;
    private WorkflowV2Actions actions;
    private AppRunQueue queue;
    private com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingStore processing;
    private AppCheckpointStore checkpoints;
    private AppRuntimeService service;

    private static final String DEFINITION = """
            {"schemaVersion":1,"name":"状态与条件","roles":{"local":{}},
             "stateSchema":{"type":"object","properties":{"lastValue":{"type":"string"}},"required":[],"additionalProperties":false},
             "initialState":{"lastValue":"initial"},
             "operations":{
               "save":{"steps":[{"id":"s","type":"state.set","key":"lastValue","value":{"ref":"input.text"}}],
                       "return":{"lastValue":{"ref":"state.lastValue"}}},
               "decide":{"steps":[{"id":"c","type":"if","condition":{"left":{"ref":"input.n"},"op":"gt","right":{"literal":10}},
                                  "then":[{"id":"big","type":"state.set","key":"lastValue","value":{"literal":"big"}}],
                                  "else":[{"id":"small","type":"state.set","key":"lastValue","value":{"literal":"small"}}]}],
                         "return":{"lastValue":{"ref":"state.lastValue"}}},
               "light":{"steps":[{"id":"l","type":"call","call":"light.set","role":"local","with":{"r":32,"g":128,"b":255,"brightness":50,"mode":"solid"}}]}},
             "entries":{"externalSave":{"type":"external","operation":"save","with":{}}}}
            """;

    private JsonNode definition;

    @BeforeEach
    void setUp() throws Exception {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "owner");
        definitions = mock(AppDefinitionStore.class);
        installations = mock(AppInstallationStore.class);
        runs = mock(AppRunStore.class);
        actions = mock(WorkflowV2Actions.class);
        queue = mock(AppRunQueue.class);
        processing = mock(com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingStore.class);
        checkpoints = mock(AppCheckpointStore.class);
        service = new AppRuntimeService(definitions, installations, runs, actions, queue, processing, checkpoints, mapper);

        definition = mapper.readTree(DEFINITION);
        when(definitions.get("app-1", 5)).thenReturn(new AppDefinitionStore.Definition("app-1", 5, definition));
        when(installations.get("owner", "inst-1")).thenReturn(new AppInstallationStore.Installation("inst-1", "app-1", 5,
                mapper.valueToTree(Map.of("local", "device-1")), true, "installed", mapper.valueToTree(Map.of("lastValue", "initial"))));
        when(installations.roleBindings(any())).thenReturn(Map.of("local", "device-1"));
        when(installations.ownerEnabled("owner")).thenReturn(true);
        when(installations.runtimeReady("inst-1")).thenReturn(true);
        when(installations.setState(eq("inst-1"), any())).thenAnswer(invocation -> invocation.getArgument(1));
        when(runs.start(anyString(), anyString())).thenReturn(true);
    }

    @AfterEach
    void clear() { GlobalContext.clear(); }

    @SuppressWarnings("unchecked")
    private Map<String, Object> invoke(String operation, Map<String, Object> input) {
        when(runs.create(eq("owner"), eq("inst-1"), eq(operation), any())).thenReturn(
                new AppRunStore.Run("run-" + operation, "inst-1", operation, mapper.valueToTree(input), "queued", null, null));
        return (Map<String, Object>) service.execute("app_invoke",
                Map.of("installationId", "inst-1", "operation", operation, "input", input));
    }

    @Test
    void invokeEnqueuesAndReturnsQueuedStatus() {
        when(queue.enqueue(eq("inst-1"), anyString(), any())).thenReturn(true);
        var result = invoke("save", Map.of("text", "hello"));
        assertEquals("queued", result.get("status"));
        assertEquals("run-save", result.get("runId"));
        verify(queue).enqueue(eq("inst-1"), anyString(), any());
    }

    @Test
    void invokeRejectsWhenQueueIsFull() {
        when(queue.enqueue(eq("inst-1"), anyString(), any())).thenReturn(false);
        when(runs.finish(eq("owner"), eq("run-save"), eq("failed"), isNull(), eq("queue_full")))
                .thenReturn(new AppRunStore.Run("run-save", "inst-1", "save", mapper.createObjectNode(), "failed", null, "queue_full"));
        var failure = assertThrows(com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure.class,
                () -> invoke("save", Map.of("text", "hello")));
        assertEquals("queue_full", failure.code);
    }

    @Test
    void executeRunInterpretsStateSetAndPersists() {
        when(runs.get("owner", "run-1")).thenReturn(new AppRunStore.Run("run-1", "inst-1", "save",
                mapper.valueToTree(Map.of("text", "hello")), "queued", null, null));
        when(runs.finish(eq("owner"), eq("run-1"), eq("succeeded"), any(), isNull()))
                .thenReturn(new AppRunStore.Run("run-1", "inst-1", "save", mapper.createObjectNode(), "succeeded",
                        mapper.valueToTree(Map.of("lastValue", "hello")), null));

        service.executeRun("owner", "run-1");

        verify(runs).start("owner", "run-1");
        verify(installations).setState(eq("inst-1"), argThat(state -> state.path("lastValue").asText().equals("hello")));
        verify(runs).finish(eq("owner"), eq("run-1"), eq("succeeded"), any(), isNull());
    }

    @Test
    void executeRunRoutesDeviceActionToRoleDevice() {
        when(runs.get("owner", "run-2")).thenReturn(new AppRunStore.Run("run-2", "inst-1", "light",
                mapper.createObjectNode(), "queued", null, null));
        when(actions.execute(eq("light.set"), eq("device-1"), anyMap(), isNull(), any()))
                .thenReturn(new WorkflowV2Actions.Result(true, null, Map.of(), Map.of()));

        service.executeRun("owner", "run-2");

        verify(actions).execute(eq("light.set"), eq("device-1"), anyMap(), isNull(), any());
    }

    @Test
    void ifSelectsBranchByCondition() {
        when(runs.get("owner", "run-3")).thenReturn(new AppRunStore.Run("run-3", "inst-1", "decide",
                mapper.valueToTree(Map.of("n", 20)), "queued", null, null));

        service.executeRun("owner", "run-3");

        verify(installations).setState(eq("inst-1"), argThat(state -> state.path("lastValue").asText().equals("big")));
    }

    @Test
    void disabledInstallationIsRejected() {
        when(installations.get("owner", "inst-1")).thenReturn(new AppInstallationStore.Installation("inst-1", "app-1", 5,
                mapper.valueToTree(Map.of("local", "device-1")), false, "installed", mapper.valueToTree(Map.of())));
        var failure = assertThrows(com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure.class,
                () -> invoke("save", Map.of("text", "x")));
        assertEquals("disabled", failure.code);
    }

    @Test
    void runQueriesRecord() {
        when(runs.get("owner", "run-9")).thenReturn(new AppRunStore.Run("run-9", "inst-1", "save", mapper.createObjectNode(),
                "succeeded", mapper.valueToTree(Map.of("lastValue", "x")), null));
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) service.execute("app_run", Map.of("runId", "run-9"));
        assertEquals("succeeded", result.get("status"));
        assertEquals(true, result.get("terminal"));
    }

    @Test
    void cancelQueuedRunSucceeds() {
        when(runs.get("owner", "run-7")).thenReturn(new AppRunStore.Run("run-7", "inst-1", "save", mapper.createObjectNode(), "queued", null, null));
        when(runs.cancelQueued("owner", "run-7")).thenReturn(true);
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) service.execute("app_cancel", Map.of("runId", "run-7"));
        assertEquals("cancelled", result.get("status"));
    }

    @Test
    void cancelRunningRunIsRejected() {
        when(runs.get("owner", "run-8")).thenReturn(new AppRunStore.Run("run-8", "inst-1", "save", mapper.createObjectNode(), "running", null, null));
        when(runs.cancelQueued("owner", "run-8")).thenReturn(false);
        var failure = assertThrows(com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure.class,
                () -> service.execute("app_cancel", Map.of("runId", "run-8")));
        assertEquals("not_cancellable", failure.code);
    }

    @Test
    void executeRunSkipsWhenNotStarted() {
        when(runs.get("owner", "run-6")).thenReturn(new AppRunStore.Run("run-6", "inst-1", "save",
                mapper.valueToTree(Map.of("text", "x")), "queued", null, null));
        when(runs.start("owner", "run-6")).thenReturn(false);

        service.executeRun("owner", "run-6");

        verify(installations, never()).setState(any(), any());
        verify(runs, never()).finish(any(), any(), any(), any(), any());
    }

    private static final String PROCESS_DEFINITION = """
            {"schemaVersion":1,"name":"处理器","roles":{"local":{}},
             "operations":{"answer":{"steps":[{"id":"p","type":"process","processorId":"proc","processorRevision":1,"timeoutSeconds":60,"with":{"text":{"ref":"input.text"}}}],
                                    "return":{"text":{"ref":"steps.p.text"}}}},
             "entries":{"externalAnswer":{"type":"external","operation":"answer","with":{}}}}
            """;

    private void installProcessDefinition() throws Exception {
        var def = mapper.readTree(PROCESS_DEFINITION);
        when(definitions.get("app-1", 5)).thenReturn(new AppDefinitionStore.Definition("app-1", 5, def));
    }

    @Test
    void processStepIssuesTaskAndMarksWaiting() throws Exception {
        installProcessDefinition();
        when(runs.get("owner", "run-p")).thenReturn(new AppRunStore.Run("run-p", "inst-1", "answer",
                mapper.valueToTree(Map.of("text", "hello")), "queued", null, null));
        when(processing.suspendApp(eq("owner"), eq("run-p"), eq("inst-1"), eq("answer"), eq("proc"), eq(1),
                eq("p"), eq(0), any(), any(), eq(60))).thenReturn("task-1");

        service.executeRun("owner", "run-p");

        verify(processing).suspendApp(eq("owner"), eq("run-p"), eq("inst-1"), eq("answer"), eq("proc"), eq(1),
                eq("p"), eq(0), any(), any(), eq(60));
        verify(runs).finish(eq("owner"), eq("run-p"), eq("waiting_processor"), any(), isNull());
    }

    @Test
    void resumeContinuesFromReadyCheckpoint() throws Exception {
        installProcessDefinition();
        var checkpoint = new AppCheckpointStore.Checkpoint("run-p", "inst-1", "answer", "proc", 1, "p", 0,
                mapper.readTree("{\"input\":{\"text\":\"hello\"},\"state\":{},\"steps\":{}}"), "task-1", "ready");
        when(checkpoints.get("owner", "run-p")).thenReturn(checkpoint);
        when(checkpoints.markResuming("owner", "run-p")).thenReturn(true);
        when(runs.resume("owner", "run-p")).thenReturn(true);
        when(runs.get("owner", "run-p")).thenReturn(new AppRunStore.Run("run-p", "inst-1", "answer",
                mapper.valueToTree(Map.of("text", "hello")), "waiting_processor", null, null));
        when(processing.task("task-1", "owner")).thenReturn(new com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingStore.Task(
                "task-1", "owner", "run-p", "app:inst-1", 0, 1, mapper.createObjectNode(), mapper.createObjectNode(),
                "completed", mapper.valueToTree(Map.of("text", "world")), "", null, null, java.time.Instant.now().plusSeconds(60)));

        service.resumeRun("owner", "run-p");

        verify(runs).finish(eq("owner"), eq("run-p"), eq("succeeded"), any(), isNull());
        verify(checkpoints).markFinished("owner", "run-p");
    }
    @Test
    void terminalContinuationDoesNotRepeatCompletedLocalPrefix() throws Exception {
        var steps = mapper.createArrayNode();
        steps.add(mapper.readTree("{\"id\":\"alreadyDone\",\"type\":\"call\",\"call\":\"light.set\",\"role\":\"local\",\"with\":{}}"));
        steps.add(mapper.readTree("{\"id\":\"remaining\",\"type\":\"state.set\",\"key\":\"lastValue\",\"value\":\"continued\"}"));
        ((com.fasterxml.jackson.databind.node.ObjectNode) definition.path("operations").path("light")).set("steps", steps);
        when(runs.get("owner", "continued-run")).thenReturn(new AppRunStore.Run("continued-run", "inst-1", "light", mapper.createObjectNode(), "queued", null, null));
        when(runs.context("owner", "continued-run")).thenReturn(mapper.readTree("{\"offset\":1}"));
        service.executeRun("owner", "continued-run");
        verifyNoInteractions(actions);
        verify(installations).setState(eq("inst-1"), argThat(state -> state.path("lastValue").asText().equals("continued")));
        verify(runs).finish(eq("owner"), eq("continued-run"), eq("succeeded"), any(), isNull());
    }

    @Test
    void disablingAnInstallationStopsPreviouslyQueuedWork() {
        when(runs.get("owner", "queued-run")).thenReturn(new AppRunStore.Run("queued-run", "inst-1", "light", mapper.createObjectNode(), "queued", null, null));
        when(installations.get("owner", "inst-1")).thenReturn(new AppInstallationStore.Installation("inst-1", "app-1", 5,
                mapper.valueToTree(Map.of("local", "device-1")), false, "installed", mapper.createObjectNode()));
        service.executeRun("owner", "queued-run");
        verifyNoInteractions(actions);
        verify(runs).finish(eq("owner"), eq("queued-run"), eq("failed"), isNull(), contains("禁用"));
    }

    @Test void recordedAudioIsPersistedAsAReferenceAndResolvedForTranscription() throws Exception {
        var artifacts = mock(com.zwbd.agentnexus.sdui.app.artifact.AppArtifactService.class);
        service.setArtifacts(artifacts);
        var operation = mapper.readTree("{\"steps\":[{\"id\":\"capture\",\"type\":\"call\",\"call\":\"audio.record\",\"role\":\"local\",\"with\":{\"durationMs\":100}},{\"id\":\"transcript\",\"type\":\"call\",\"call\":\"audio.transcribe\",\"with\":{\"audio\":{\"ref\":\"steps.capture.audio\"}}}],\"return\":{\"audio\":{\"ref\":\"steps.capture.audio\"},\"text\":{\"ref\":\"steps.transcript.text\"}}}");
        ((com.fasterxml.jackson.databind.node.ObjectNode) definition.path("operations")).set("record", operation);
        var pcm = new byte[]{1, 2};
        var payload = new com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.AudioPayload(pcm, 22050, 1, 16);
        when(actions.execute(eq("audio.record"), eq("device-1"), anyMap(), isNull(), any())).thenReturn(new WorkflowV2Actions.Result(true, null, null,
                Map.of("audio", new com.zwbd.agentnexus.sdui.orchestration.runtime.RecordingProduct(payload))));
        when(artifacts.upload("owner", "audio", "audio/pcm;rate=22050;channels=1;bits=16", pcm)).thenReturn(Map.of("artifactId", "audio-id"));
        when(artifacts.content("owner", "audio-id")).thenReturn(pcm);
        when(actions.execute(eq("audio.transcribe"), isNull(), anyMap(), isNull(), any())).thenReturn(new WorkflowV2Actions.Result(true, null, null, Map.of("text", "hello")));
        when(runs.get("owner", "audio-run")).thenReturn(new AppRunStore.Run("audio-run", "inst-1", "record", mapper.createObjectNode(), "queued", null, null));
        service.executeRun("owner", "audio-run");
        verify(actions).execute(eq("audio.transcribe"), isNull(), argThat(args -> args.get("audio") == pcm), isNull(), any());
        verify(runs).finish(eq("owner"), eq("audio-run"), eq("succeeded"), argThat(result ->
                result.path("audio").path("artifactId").asText().equals("audio-id") && !result.toString().contains("pcm") && result.path("text").asText().equals("hello")), isNull());
    }

    @Test void disablingOwnerStopsPreviouslyQueuedWork() {
        when(runs.get("owner", "queued-owner")).thenReturn(new AppRunStore.Run("queued-owner", "inst-1", "light", mapper.createObjectNode(), "queued", null, null));
        when(installations.ownerEnabled("owner")).thenReturn(false);
        service.executeRun("owner", "queued-owner");
        verifyNoInteractions(actions);
        verify(runs).finish(eq("owner"), eq("queued-owner"), eq("failed"), isNull(), contains("账号"));
    }

    @Test void revokedExternalCredentialsStopQueuedRunsBeforeAnyDeviceEffect() {
        var external = mock(com.zwbd.agentnexus.sdui.app.external.AppExternalStore.class);
        service.setExternal(external);
        when(runs.get("owner", "external-run")).thenReturn(new AppRunStore.Run("external-run", "inst-1", "light", mapper.createObjectNode(), "queued", null, null));
        when(runs.context("owner", "external-run")).thenReturn(mapper.valueToTree(Map.of("externalGrantId", "revoked")));
        doThrow(new com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure("credential_revoked", 401, "凭据已撤销", null))
                .when(external).requireActive("owner", "inst-1", "revoked");
        service.executeRun("owner", "external-run");
        verifyNoInteractions(actions);
        verify(runs).finish(eq("owner"), eq("external-run"), eq("failed"), isNull(), contains("撤销"));
    }

}
