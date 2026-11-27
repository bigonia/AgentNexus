package com.zwbd.agentnexus.sdui.v2.transport.sink;

import com.zwbd.agentnexus.sdui.orchestration.contract.FlowInteraction;
import com.zwbd.agentnexus.sdui.v2.business.BusinessInteraction;
import org.springframework.context.event.EventListener;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/** Translates the v2 business interaction event into the orchestration-owned runtime event. */
@Component
public class OrchestrationInteractionBridge {

    private final ApplicationEventPublisher events;

    public OrchestrationInteractionBridge(ApplicationEventPublisher events) {
        this.events = events;
    }

    @EventListener
    public void onInteraction(BusinessInteraction interaction) {
        if (interaction != null && !interaction.triggerId().endsWith("#route")) {
            events.publishEvent(new FlowInteraction(interaction.deviceId(), interaction.token()));
        }
    }
}
