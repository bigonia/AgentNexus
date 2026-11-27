package com.zwbd.agentnexus.sdui.orchestration.edit;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceSlots;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.validate.BusinessConfigChecker;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BusinessEditorConverterTest {

    @Test
    void insertsAndWiresTtsUsingRuntimeContractSlots() {
        BusinessDefinition definition = BusinessDefinition.of("biz", "Biz", "", DeviceSlots.LOCAL_ONLY,
                List.of(), List.of(Flow.of("say", FlowEntry.external("say", Map.of("text", "text")),
                        List.of(FlowStep.platformStep("audio.play")
                                .withParameters(Map.of("audio", ValueArgument.of("@say.text")))))), false);
        BusinessDefinitionStore store = mock(BusinessDefinitionStore.class);
        when(store.find("biz")).thenReturn(Optional.of(new BusinessDefinitionStore.Stored(definition, 1)));
        when(store.save(any(), eq("editor"), eq(1))).thenAnswer(invocation ->
                new BusinessDefinitionStore.Stored(invocation.getArgument(0), 2));
        BusinessConfigChecker checker = mock(BusinessConfigChecker.class);
        when(checker.check(any())).thenReturn(new BusinessConfigChecker.Result(List.of(), null));
        BusinessEditorService editor = new BusinessEditorService(store, checker, new BusinessEditorPayloadParser());

        var result = editor.insertConverter("biz", "say", 0, "ai.tts", "@say.text", "with", "audio");

        assertThat(result.ok()).isTrue();
        List<FlowStep> steps = result.definition().flow("say").orElseThrow().steps();
        assertThat(steps).hasSize(2);
        assertThat(steps.get(0).action()).isEqualTo("ai.tts");
        assertThat(steps.get(0).with()).containsEntry("text", ValueArgument.of("@say.text"));
        assertThat(steps.get(0).produces()).containsKey("audio");
        String converted = steps.get(0).produces().get("audio").wire();
        assertThat(steps.get(1).with()).containsEntry("audio", ValueArgument.of(converted));
    }

    @Test
    void rejectsConverterWhenTargetDoesNotConsumeTheDeclaredSource() {
        BusinessDefinition definition = BusinessDefinition.of("biz", "Biz", "", DeviceSlots.LOCAL_ONLY,
                List.of(), List.of(Flow.of("say", FlowEntry.external("say", Map.of("text", "text")),
                        List.of(FlowStep.platformStep("audio.play")
                                .withParameters(Map.of("audio", ValueArgument.of("@other.audio")))))), false);
        BusinessDefinitionStore store = mock(BusinessDefinitionStore.class);
        when(store.find("biz")).thenReturn(Optional.of(new BusinessDefinitionStore.Stored(definition, 1)));
        BusinessEditorService editor = new BusinessEditorService(store, mock(BusinessConfigChecker.class),
                new BusinessEditorPayloadParser());

        var result = editor.insertConverter("biz", "say", 0, "ai.tts", "@say.text", "with", "audio");

        assertThat(result.ok()).isFalse();
        verify(store, never()).save(any(), any(), any(Integer.class));
    }

    @Test
    void rewiresUiBindingForSttConversion() {
        FlowStep show = new FlowStep(com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole.LOCAL,
                "ui.show", Map.of(), Map.of(), "home", Map.of("text", ValueArgument.of("@say.audio")));
        BusinessDefinition definition = BusinessDefinition.of("biz", "Biz", "", DeviceSlots.LOCAL_ONLY,
                List.of(), List.of(Flow.of("say", FlowEntry.external("say", Map.of("audio", "audio")),
                        List.of(show))), false);
        BusinessDefinitionStore store = mock(BusinessDefinitionStore.class);
        when(store.find("biz")).thenReturn(Optional.of(new BusinessDefinitionStore.Stored(definition, 1)));
        when(store.save(any(), eq("editor"), eq(1))).thenAnswer(invocation ->
                new BusinessDefinitionStore.Stored(invocation.getArgument(0), 2));
        BusinessConfigChecker checker = mock(BusinessConfigChecker.class);
        when(checker.check(any())).thenReturn(new BusinessConfigChecker.Result(List.of(), null));
        BusinessEditorService editor = new BusinessEditorService(store, checker, new BusinessEditorPayloadParser());

        var result = editor.insertConverter("biz", "say", 0, "ai.stt", "@say.audio", "bind", "text");

        assertThat(result.ok()).isTrue();
        List<FlowStep> steps = result.definition().flow("say").orElseThrow().steps();
        assertThat(steps.get(0).action()).isEqualTo("ai.stt");
        assertThat(steps.get(0).with()).containsEntry("audio", ValueArgument.of("@say.audio"));
        assertThat(steps.get(0).produces()).containsKey("text");
        assertThat(steps.get(1).bind().get("text").reference()).isEqualTo(steps.get(0).produces().get("text"));
    }
}
