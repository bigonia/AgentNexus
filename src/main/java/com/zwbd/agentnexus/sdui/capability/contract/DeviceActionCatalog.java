package com.zwbd.agentnexus.sdui.capability.contract;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;

/** Device-facing action documentation query used by capability management adapters. */
public interface DeviceActionCatalog {

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ParameterDocumentation(String name, String type, Boolean required,
                                 Integer min, Integer max, String unit,
                                 @JsonInclude(JsonInclude.Include.NON_EMPTY) List<?> values) { }

    record ActionDocumentation(String description, List<ParameterDocumentation> parameters,
                               String parametersSource, List<String> usableIn) { }

    record DeviceAction(String name, List<String> usableIn, boolean usableInBinding,
                        boolean usableInRequest, List<ParameterDocumentation> params,
                        String description, List<ParameterDocumentation> parameters) { }

    List<DeviceAction> deviceActions(DeviceCapabilities schema);
}
