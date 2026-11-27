package com.zwbd.agentnexus.sdui.orchestration.edit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.validate.ActionContractSource;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceSlots;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;
import com.zwbd.agentnexus.sdui.orchestration.validate.PlatformActionContracts;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class BusinessEditorResourceProjectionTest {

    @Test
    void serializesTypedResourceDrawerWithItsEstablishedFieldNames() {
        var response = new BusinessEditorResourceQueryService.ResourceDrawer("biz-1",
                List.of(new BusinessEditorResourceQueryService.UiResourceItem(
                        "ui", "home", "local", "text", true, "uis", List.of("start"))),
                List.of(new BusinessEditorResourceQueryService.ValueResourceItem(
                        "value", "@start.audio", "audio", "start", "flows[0].entries[0]", true, -1, true)));

        JsonNode json = new ObjectMapper().valueToTree(response);

        assertThat(json.get("businessId").asText()).isEqualTo("biz-1");
        assertThat(json.get("uis").get(0).get("kind").asText()).isEqualTo("ui");
        assertThat(json.get("uis").get(0).get("referencedBy").get(0).asText()).isEqualTo("start");
        assertThat(json.get("values").get(0).get("transient").asBoolean()).isTrue();
        assertThat(json.get("values").get(0).has("transientValue")).isFalse();
    }

    @Test
    void resourceDrawerProjectsValuesFromTheSharedValueTableFacts() {
        BusinessEditorService editor = mock(BusinessEditorService.class);
        BusinessDefinition definition = BusinessDefinition.of("biz-1", "Audio", "", DeviceSlots.LOCAL_ONLY,
                List.of(), List.of(Flow.of("capture", FlowEntry.external("capture",
                        java.util.Map.of("audio", "audio")), List.of())), false);
        when(editor.current("biz-1")).thenReturn(definition);
        BusinessEditorResourceQueryService service = new BusinessEditorResourceQueryService(
                editor, mock(ActionContractSource.class), null);

        var drawer = service.resources("biz-1").orElseThrow();

        assertThat(drawer.values()).containsExactly(new BusinessEditorResourceQueryService.ValueResourceItem(
                "value", "@capture.audio", "audio", "capture",
                "flows[0].entry.values.audio", true, -1, true));
    }

    @Test
    void allStepOutputsAreListedAsFlowResources() {
        BusinessEditorService editor = mock(BusinessEditorService.class);
        FlowStep tts = FlowStep.platformStep(PlatformActionContracts.AI_TTS).withProduces(
                java.util.Map.of("audio", new ValueReference("speech.audio")));
        FlowStep recording = FlowStep.deviceStep(DeviceRole.LOCAL, "audio.record.stop").withProduces(
                java.util.Map.of("audio", new ValueReference("recording.audio")));
        BusinessDefinition definition = BusinessDefinition.of("biz-1", "Audio", "", DeviceSlots.LOCAL_ONLY,
                List.of(), List.of(Flow.of("capture", FlowEntry.external("capture",
                        java.util.Map.of("text", "text")), List.of(tts, recording))), false);
        when(editor.current("biz-1")).thenReturn(definition);
        ActionContractSource contracts = mock(ActionContractSource.class);
        when(contracts.output("audio.record.stop", "audio")).thenReturn(java.util.Optional.of(ValueType.AUDIO));
        BusinessEditorResourceQueryService service = new BusinessEditorResourceQueryService(editor, contracts, null);

        var drawer = service.resources("biz-1").orElseThrow();

        assertThat(drawer.values()).extracting(BusinessEditorResourceQueryService.ValueResourceItem::name)
                .containsExactly("@capture.text", "@speech.audio", "@recording.audio");
    }
}
