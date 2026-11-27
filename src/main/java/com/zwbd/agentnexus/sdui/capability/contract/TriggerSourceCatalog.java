package com.zwbd.agentnexus.sdui.capability.contract;

import java.util.List;

/** Read-only catalog of trigger source wire identifiers available to business definitions. */
public interface TriggerSourceCatalog {
    record Source(String source, String idPrefix) {
    }

    List<Source> sources();
}
