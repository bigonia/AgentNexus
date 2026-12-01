package com.zwbd.agentnexus.sdui.orchestration.compile;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.orchestration.model.*;
import com.zwbd.agentnexus.sdui.orchestration.plan.*;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.v2.business.*;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class LocalExecutionCompilerTest {
    private static final String HASH = "a".repeat(64);
    private final DeviceCapabilities schema = new DeviceCapabilities(List.of(
            action("resource.consume"), action("audio.capture.start"), action("audio.capture.toggle"),
            action("audio.capture.stop"), action("audio.playback.start"), action("audio.playback.stop"),
            new DeviceCapabilities.Action("feedback.rgb.sequence.play", List.of(), List.of("request"))), null);

    private static DeviceCapabilities.Action action(String name) {
        return new DeviceCapabilities.Action(name, List.of(), List.of("request", "binding"));
    }

    private SceneCompiler.Result compile(String action, Map<String, ValueArgument> params) {
        var step = new FlowStep(DeviceRole.LOCAL, action, params, Map.of(), null, Map.of());
        var flow = Flow.of("run", FlowEntry.external("run", Map.of()), List.of(step));
        var definition = BusinessDefinition.of("business", "", "", DeviceSlots.LOCAL_ONLY, List.of(), List.of(flow), false);
        var catalog = TriggerCatalog.compile(definition).catalog();
        var result = SceneCompiler.compile(definition, catalog, DeviceRole.LOCAL, schema);
        var restored = ScenePlanCodec.decode("business", ScenePlanCodec.toMap(catalog, result.scenes(), result.platformSteps(), List.of()));
        assertEquals(result.scenes(), restored.scenes());
        var dependencies = new com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService(null, null, null, null, null)
                .dependencies(Map.of("device", restored), new com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings("device", List.of()));
        long resources = result.scenes().stream().flatMap(scene -> scene.bindings().stream())
                .flatMap(binding -> binding.responses().stream()).filter(response -> response.resource() != null).count();
        assertTrue(dependencies.size() >= resources);
        return result;
    }

    @Test
    void frozenResourceConsumesByHashAndSurvivesFrozenPlanRoundTrip() {
        var resource = new ValueArgument.Catalog("asset", null, Map.of("sha256", HASH, "type", "pcm_s16le", "size", 100));
        var result = compile("audio.play", Map.of("audio", resource, "volume", ValueArgument.of(30), "loop", ValueArgument.of(false)));
        assertTrue(result.ok(), result.messages().toString());
        assertTrue(result.platformSteps().isEmpty());
        var response = result.scenes().get(0).bindings().get(0).responses().get(0);
        assertEquals("resource.consume", response.action());
        assertEquals(Map.of("sha256", HASH, "wait", true, "volume", 30, "loop", false), response.params());
        assertEquals(resource, response.resource());
        var config = new TriggerBinding("button.pwr.short_press", TriggerSource.PHYSICAL, null,
                List.of(new ResponseStep(response.action(), response.params())), true, "report");
        assertEquals(config, TriggerBinding.fromPersisted(config.toPersisted()));
        assertEquals(true, config.toWire().get("report_after"));
        assertEquals("report", config.toWire().get("report_token"));
    }

    @Test
    void runtimeReferenceAndUnfrozenResourceStayOnPlatform() {
        for (var input : List.of(ValueArgument.of("@audio"), new ValueArgument.Catalog("asset", null, Map.of()))) {
            var result = compile("audio.play", Map.of("audio", input));
            assertTrue(result.ok(), result.messages().toString());
            assertEquals(1, result.platformSteps().size());
            assertTrue(result.scenes().get(0).bindings().get(0).responses().isEmpty());
            assertTrue(result.scenes().get(0).bindings().get(0).reportAfter());
        }
    }

    @Test
    void toggleSinksWithBusinessContextButTimedKeepsPlatformExecution() {
        for (String operation : List.of("start", "toggle", "stop")) {
            var local = compile("audio.record", Map.of("mode", ValueArgument.of("toggle"), "operation", ValueArgument.of(operation)));
            assertTrue(local.ok(), local.messages().toString());
            assertTrue(local.platformSteps().isEmpty());
            var response = local.scenes().get(0).bindings().get(0).responses().get(0);
            assertEquals("audio.capture." + operation, response.action());
            assertEquals("business", response.params().get("context"));
        }
        var timed = compile("audio.record", Map.of("mode", ValueArgument.of("timed"), "duration_ms", ValueArgument.of(3000)));
        assertEquals(1, timed.platformSteps().size());
        assertEquals("timed", timed.platformSteps().get(0).step().with().get("mode").raw());
        assertEquals(3000, timed.platformSteps().get(0).step().with().get("duration_ms").raw());
    }

    @Test
    void reportAfterRejectsExplicitEmitInBothFrozenAndWireValidation() {
        assertThrows(IllegalArgumentException.class, () -> new SceneDraft.Binding(SceneDraft.TriggerKind.DEVICE, "button.pwr.short_press",
                List.of(new SceneDraft.Response("business.interaction", Map.of("token", "report"))), true));
        var binding = new TriggerBinding("button.pwr.short_press", TriggerSource.PHYSICAL, null,
                List.of(ResponseStep.of("business.interaction", Map.of("token", "report"))), true, "report");
        var validation = new BusinessConfigValidator(new V2ProtocolProperties()).validate(null,
                BusinessConfig.ofScene("device", "scene", List.of(binding)));
        assertFalse(validation.ok());
        assertTrue(validation.errors().stream().anyMatch(error -> error.contains("互斥")));
    }
    @Test
    void bindingReportTokenIsIssuedWithDeploymentAndFlowAndSurvivesRestore() {
        var tokens = org.mockito.Mockito.mock(InteractionTokenService.class);
        org.mockito.Mockito.when(tokens.issue(com.zwbd.agentnexus.sdui.orchestration.contract.InteractionToken.Domain.REPORT,
                "device", "button.pwr.short_press", "deployment", "flow")).thenReturn("report-token");
        var service = new BusinessConfigService(null, null, tokens, null, new V2ProtocolProperties(), null, null);
        var binding = new TriggerBinding("button.pwr.short_press", TriggerSource.PHYSICAL, null, List.of(), true, null);
        var prepared = service.prepareForDeployment("device", BusinessConfig.ofScene("device", "scene", List.of(binding)), "deployment", "flow");
        assertEquals(List.of("report-token"), prepared.issuedTokens());
        assertTrue(prepared.config().triggers().get(0).responses().isEmpty());
        assertEquals("report-token", prepared.config().triggers().get(0).reportToken());
        assertEquals(prepared.config(), BusinessConfig.fromPersisted("device", prepared.config().toPersisted()));
    }

    @Test
    void runtimeOptionsCannotSinkEvenWhenResourceContentIsFrozen() {
        var input = new ValueArgument.Catalog("asset", null, Map.of("sha256", HASH));
        var result = compile("audio.play", Map.of("audio", input, "volume", ValueArgument.of("@volume")));
        assertTrue(result.scenes().get(0).bindings().get(0).responses().isEmpty());
        assertEquals(1, result.platformSteps().size());
    }

    @Test
    void fixedLightSequenceSinksThroughMaterializedResource() {
        var resource = new ValueArgument.Catalog("light-asset", null,
                Map.of("sha256", HASH, "type", "rgb_sequence", "size", 128));
        var result = compile("light.sequence", Map.of(
                "creationId", ValueArgument.of("creation-1"), "resource", resource,
                "repeat", ValueArgument.of(0), "brightness", ValueArgument.of(60)));
        assertTrue(result.ok(), result.messages().toString());
        assertTrue(result.platformSteps().isEmpty());
        var response = result.scenes().get(0).bindings().get(0).responses().get(0);
        assertEquals("resource.consume", response.action());
        assertEquals(Map.of("sha256", HASH, "wait", true, "loop", true), response.params());
        assertEquals(resource, response.resource());
    }

    @Test
    void lightSequenceWithoutMaterializedResourceStaysOnPlatform() {
        var result = compile("light.sequence", Map.of(
                "creationId", ValueArgument.of("creation-1"), "repeat", ValueArgument.of(2)));
        assertEquals(1, result.platformSteps().size());
        assertEquals("light.sequence", result.platformSteps().get(0).step().action());
    }
}
