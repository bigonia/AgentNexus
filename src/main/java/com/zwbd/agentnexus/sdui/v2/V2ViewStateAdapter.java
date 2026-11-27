package com.zwbd.agentnexus.sdui.v2;

import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver;
import org.springframework.stereotype.Component;

import java.util.Map;

/** Adapts orchestration view-state updates to the v2 display snapshot resolver. */
@Component
public class V2ViewStateAdapter implements FlowRuntimePorts.ViewState {

    private final SectionViewResolver sectionViews;

    public V2ViewStateAdapter(SectionViewResolver sectionViews) {
        this.sectionViews = sectionViews;
    }

    @Override
    public void remember(String deviceId, Map<String, Object> section, String sceneId) {
        sectionViews.remember(deviceId, section, sceneId);
    }
}
