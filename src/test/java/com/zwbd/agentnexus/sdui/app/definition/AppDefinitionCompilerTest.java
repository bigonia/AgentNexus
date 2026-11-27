package com.zwbd.agentnexus.sdui.app.definition;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.v2.display.V2SectionCatalog;
import com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingStore;
import com.zwbd.agentnexus.sdui.workflow.WorkflowV2Actions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class AppDefinitionCompilerTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private AppDefinitionCompiler compiler;
    private ObjectNode app;

    @BeforeEach
    void setup() throws Exception {
        var actions = mock(WorkflowV2Actions.class);
        when(actions.specs()).thenCallRealMethod();
        var templates = mock(UiTemplateCatalog.class);
        var nativeTemplates = new V2SectionCatalog();
        when(templates.get(anyString())).thenAnswer(invocation -> nativeTemplates.get(invocation.getArgument(0)).map(t ->
                new UiTemplateCatalog.Template(t.type(), t.displayName(), t.interactive(), t.displayFields().stream().map(this::field).toList(), t.constraints())));
        compiler = new AppDefinitionCompiler(mapper, new AppSchema(mapper), actions, mock(WorkflowProcessingStore.class), templates);
        try (var stream = getClass().getResourceAsStream("/app/app-example.json")) { app = (ObjectNode) mapper.readTree(stream); }
    }

    private UiTemplateCatalog.Field field(V2SectionCatalog.Field f) {
        return new UiTemplateCatalog.Field(f.name(), f.type(), f.label(), f.defaultValue(), f.min(), f.max(), f.options(), f.description(), f.required(), f.parameterizable(),
                f.children() == null ? List.of() : f.children().stream().map(this::field).toList());
    }

    private ArrayNode lightSteps() { return (ArrayNode) app.path("operations").path("light").path("steps"); }
    private ObjectNode light() { return (ObjectNode) lightSteps().get(0); }
    private AppDefinitionCompiler.LocalPrefix lightPlan(AppDefinitionCompiler.Review review) {
        return review.executionPlans().stream().filter(p -> p.entry().equals("chooseLight")).findFirst().orElseThrow();
    }

    @Test
    void exampleSupportsNamedPagesMenuChoicesAndExternalEntryWithoutDeviceIds() {
        var review = compiler.review(app);
        assertTrue(review.ok(), review.problems().toString());
        assertEquals("draft", review.phase());
        assertEquals(List.of("turnOn"), lightPlan(review).stepIds());
        assertTrue(review.executionPlans().stream().filter(p -> p.entry().equals("externalLight")).findFirst().orElseThrow().stepIds().isEmpty());
        assertTrue(review.warnings().stream().anyMatch(w -> w.contains("不可直接下发")));
    }

    @Test
    void crossDeviceStepStopsThePrefixAndNeverSinksLaterLocalActions() {
        ((ObjectNode) app.get("roles")).putObject("peer");
        lightSteps().add(mapper.createObjectNode().put("id", "peerOff").put("type", "call").put("call", "light.off").put("role", "peer").set("with", mapper.createObjectNode()));
        lightSteps().add(mapper.createObjectNode().put("id", "localOff").put("type", "call").put("call", "light.off").put("role", "local").set("with", mapper.createObjectNode()));
        var review = compiler.review(app);
        assertTrue(review.ok(), review.problems().toString());
        assertEquals(List.of("turnOn"), lightPlan(review).stepIds());
        assertEquals("peerOff", lightPlan(review).boundary());
    }

    @Test
    void menuCannotOverrideNativeNavigationOrReferenceMissingChoices() {
        ((ObjectNode) app.path("entries").path("openMenu")).put("view", "menu");
        var review = compiler.review(app);
        assertFalse(review.ok());
        assertEquals("/entries/openMenu/event", review.problems().get(0).path());
        ((ObjectNode) app.path("entries").path("openMenu")).put("view", "home");
        ((ObjectNode) app.path("entries").path("chooseLight")).put("value", "missing");
        assertEquals("/entries/chooseLight/value", compiler.review(app).problems().get(0).path());
    }

    @Test
    void recursiveOperationCallsAreRejected() {
        light().put("call", "operation.light"); light().remove("role"); light().set("with", mapper.createObjectNode());
        var review = compiler.review(app);
        assertFalse(review.ok());
        assertTrue(review.problems().get(0).expected().contains("递归"));
    }

    @Test
    void optionalInputCannotBeUsedAsGuaranteedValue() throws Exception {
        var operation = (ObjectNode) app.path("operations").path("light");
        operation.set("inputSchema", mapper.readTree("""
                {"type":"object","properties":{"brightness":{"type":"integer"}}}
                """));
        ((ObjectNode) light().get("with")).set("brightness", mapper.valueToTree(Map.of("ref", "input.brightness")));
        var review = compiler.review(app);
        assertFalse(review.ok());
        assertTrue(review.problems().get(0).path().endsWith("/brightness/ref"));
    }

    @Test
    void referencesAreTypeCheckedAndRuntimeValuesFormPlatformBoundary() throws Exception {
        app.set("stateSchema", mapper.readTree("""
                {"type":"object","properties":{"brightness":{"type":"integer"}},"required":["brightness"],"additionalProperties":false}
                """));
        app.set("initialState", mapper.valueToTree(Map.of("brightness", 50)));
        ((ObjectNode) light().get("with")).set("brightness", mapper.valueToTree(Map.of("ref", "state.brightness")));
        var review = compiler.review(app);
        assertTrue(review.ok(), review.problems().toString());
        assertTrue(lightPlan(review).stepIds().isEmpty());
        assertEquals("turnOn", lightPlan(review).boundary());
        ((ObjectNode) app.path("stateSchema").path("properties").path("brightness")).put("type", "string");
        ((ObjectNode) app.path("initialState")).put("brightness", "wrong");
        assertFalse(compiler.review(app).ok());
    }

    @Test
    void branchOutputDoesNotLeakToOuterSequence() throws Exception {
        lightSteps().removeAll();
        lightSteps().add(mapper.readTree("""
                {"id":"branch","type":"if","condition":{"left":1,"op":"eq","right":1},
                 "then":[{"id":"capture","type":"call","call":"audio.record","role":"local","with":{"durationMs":100}}],"else":[]}
                """));
        lightSteps().add(mapper.readTree("""
                {"id":"transcribe","type":"call","call":"audio.transcribe","with":{"audio":{"ref":"steps.capture.audio"}}}
                """));
        var review = compiler.review(app);
        assertFalse(review.ok());
        assertTrue(review.problems().get(0).path().endsWith("/audio/ref"));
    }

    @Test
    void luaSectionKeepsExistingTypeAndDefersDeviceContractChecks() {
        ((ObjectNode) app.path("views").path("home")).put("sectionType", "custom.status");
        var review = compiler.review(app);
        assertTrue(review.ok(), review.problems().toString());
        assertTrue(review.dependencies().stream().anyMatch(d -> d.get("kind").equals("lua_section")));
        assertTrue(review.warnings().stream().anyMatch(w -> w.contains("page_*")));
    }

    @Test
    void unknownNativePageAndMissingPageTargetAreRejected() {
        ((ObjectNode) app.path("views").path("home")).put("sectionType", "chart_section");
        assertEquals("/views/home/sectionType", compiler.review(app).problems().get(0).path());
        ((ObjectNode) app.path("views").path("home")).put("sectionType", "text_section");
        ((ObjectNode) app.path("operations").path("home").path("steps").get(0).path("with")).put("pageId", "missing");
        assertFalse(compiler.review(app).ok());
    }

    @Test
    void pageFieldsMustMatchDeclaredNativeTypes() {
        ((ObjectNode) app.path("views").path("home").path("fields")).put("text", 123);
        assertEquals("/views/home/fields/text", compiler.review(app).problems().get(0).path());
    }

    @Test
    void literalDataIsNotInterpretedAsReference() throws Exception {
        var schemas = new AppSchema(mapper);
        var schema = mapper.readTree("""
                {"type":"object","properties":{"ref":{"type":"string"}},"required":["ref"],"additionalProperties":false}
                """ );
        assertDoesNotThrow(() -> schemas.value(mapper.readTree("{\"literal\":{\"ref\":\"not-a-reference\"}}"), schema, Map.of(), "/input", true));
        assertThrows(AppSchema.Invalid.class, () -> schemas.value(mapper.readTree("{\"ref\":\"not-a-reference\"}"), schema, Map.of(), "/input", true));
    }

    @Test
    void invalidSchemaBoundsCannotBeSaved() throws Exception {
        app.set("stateSchema", mapper.readTree("""
                {"type":"object","properties":{"value":{"type":"integer","minimum":10,"maximum":1}}}
                """));
        app.set("initialState", mapper.createObjectNode());
        assertEquals("/stateSchema/properties/value", compiler.review(app).problems().get(0).path());
    }
}
