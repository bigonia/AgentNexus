package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceActionCatalog;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/** Application-facing action catalog port shared by editing, diagnostics and management queries. */
public interface ActionCatalog {

    List<ContractEntry> catalogFor(DeviceCapabilities schema);

    Optional<ContractEntry> entryOf(DeviceCapabilities schema, String action);

    DeviceActionCatalog.ActionDocumentation documentation(DeviceCapabilities schema, ContractEntry entry);

    Set<String> platformActionNames();
}
