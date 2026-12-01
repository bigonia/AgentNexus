package com.zwbd.agentnexus.sdui.app.installation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.business.*;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AppTerminalCompilerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final AppTerminalCompiler compiler = new AppTerminalCompiler(mapper);

    private com.fasterxml.jackson.databind.JsonNode example() throws Exception {
        try (var input = getClass().getResourceAsStream("/app/app-example.json")) { return mapper.readTree(input); }
    }

    @Test
    void frozenMenuAndPageBindingsPassProtocolValidationAndSurvivePersistence() throws Exception {
        var projection = compiler.compile("install-a", "device", "local", example());
        var validation = new BusinessConfigValidator(new V2ProtocolProperties()).validate(null, projection.config());
        assertTrue(validation.ok(), validation.errorSummary());
        assertNotNull(projection.config().initialPageId());
        var restored = BusinessConfig.fromPersisted("device", mapper.convertValue(mapper.valueToTree(projection.config().toPersisted()), Map.class));
        assertEquals(projection.config(), restored);
        assertTrue(restored.pages().stream().filter(page -> page.sceneId() != null).allMatch(page -> restored.hasScene(page.sceneId())));
        assertTrue(projection.routes().values().stream().anyMatch(route -> ((Map<?, ?>) route).get("entry").equals("chooseLight")));
        assertFalse(projection.routes().values().stream().anyMatch(route -> ((Map<?, ?>) route).get("entry").equals("chooseBack")));
    }

    @Test
    void platformBoundaryNeverMovesLaterPagesAheadAndContinuationSkipsOnlyCompletedPrefix() throws Exception {
        var definition = example();
        ArrayNode steps = (ArrayNode) definition.path("operations").path("openMenu").path("steps");
        steps.add(mapper.readTree("{\"id\":\"cloud\",\"type\":\"state.set\",\"key\":\"x\",\"value\":1}"));
        steps.add(mapper.readTree("{\"id\":\"later\",\"type\":\"call\",\"call\":\"page.open\",\"with\":{\"pageId\":\"home\"}}"));
        var projection = compiler.compile("install-a", "device", "local", definition);
        var binding = projection.config().findBinding("button.plus.short_press");
        assertEquals(2, binding.responses().size());
        assertEquals(ResponseStep.PAGE, binding.responses().get(0).action());
        String token = (String) binding.responses().get(1).params().get("token");
        assertEquals(Map.of("entry", "openMenu", "offset", 1), projection.routes().get(token));
    }

    @Test
    void separateInstallationsCannotCollideOnPageOrSceneIdentity() throws Exception {
        var first = compiler.compile("first", "device", "local", example());
        var second = compiler.compile("second", "device", "local", example());
        assertTrue(first.config().pages().stream().noneMatch(a -> second.config().pages().stream().anyMatch(b -> a.pageId().equals(b.pageId()))));
        assertTrue(first.config().scenes().stream().noneMatch(a -> second.config().hasScene(a.id())));
    }
}
