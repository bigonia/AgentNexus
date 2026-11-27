package com.zwbd.agentnexus.sdui.orchestration.edit;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Translates editor HTTP-shaped payloads into orchestration model values. */
@Component
public class BusinessEditorPayloadParser {

    public Flow flow(Map<String, Object> payload) {
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("id", "__probe__");
        wrapper.put("name", "__probe__");
        wrapper.put("devices", Map.of("local", Map.of()));
        wrapper.put("flows", List.of(payload));
        return BusinessDefinitionCodec.fromMap(wrapper).flows().get(0);
    }

    public FlowStep step(Map<String, Object> payload) {
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("id", "__probe__");
        wrapper.put("name", "__probe__");
        wrapper.put("devices", Map.of("local", Map.of()));
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("key", "__probe__");
        flow.put("steps", List.of(payload));
        wrapper.put("flows", List.of(flow));
        return BusinessDefinitionCodec.fromMap(wrapper).flows().get(0).steps().get(0);
    }

    public UiResource ui(Map<String, Object> payload) {
        Map<String, Object> wrapper = new LinkedHashMap<>();
        wrapper.put("id", "__probe__");
        wrapper.put("name", "__probe__");
        wrapper.put("devices", Map.of("local", Map.of()));
        wrapper.put("uis", List.of(payload));
        return BusinessDefinitionCodec.fromMap(wrapper).uis().get(0);
    }
}
