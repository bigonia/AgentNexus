package com.zwbd.agentnexus.sdui.v2.business;

import com.zwbd.agentnexus.sdui.capability.contract.TriggerSourceCatalog;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/** Projects v2 trigger-source wire identifiers into the orchestration catalog contract. */
@Component
public class V2TriggerSourceCatalog implements TriggerSourceCatalog {
    @Override
    public List<Source> sources() {
        return Arrays.stream(TriggerSource.values())
                .map(source -> new Source(source.wire(), source.idPrefix()))
                .toList();
    }
}
