package com.zwbd.agentnexus.sdui.orchestration.catalog;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityDeviceDirectory;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import com.zwbd.agentnexus.sdui.orchestration.contract.ActionCatalog;
import com.zwbd.agentnexus.sdui.orchestration.contract.ContractEntry;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Account-scoped AI view that joins reported device capabilities with the business-maintained action guide. */
@Service
@RequiredArgsConstructor
public class AiActionDirectoryService {

    private final CapabilityDeviceDirectory devices;
    private final CapabilityManagementQuery capabilities;
    private final ActionCatalog actionCatalog;
    private final ObjectMapper objectMapper;

    public Directory directory() {
        Guide guide = loadGuide();
        List<DeviceCatalog> deviceCatalogs = devices.findOwnedBy(GlobalContext.getUserId()).stream()
                .map(device -> {
                    String deviceId = device.deviceId();
                    CapabilityManagementQuery.SummaryProjection summary = capabilities.summary(deviceId);
                    List<Action> actions = capabilities.documentedActions(deviceId).stream()
                            .map(action -> {
                                GuideEntry entry = guide.actions().get(action.name());
                                return new Action(action.name(), "device_schema", action.usableIn(), action.usableInBinding(),
                                        action.usableInRequest(), action.params(), action.description(),
                                        entry == null ? null : entry.meaning(),
                                        entry == null ? null : entry.whenToUse(), entry == null,
                                        action.parameters());
                            }).collect(java.util.stream.Collectors.toCollection(java.util.ArrayList::new));
                    actionCatalog.platformActionNames().stream().sorted().forEach(name -> {
                        ContractEntry contract = actionCatalog.entryOf(null, name).orElse(null);
                        if (contract == null) return;
                        var documentation = actionCatalog.documentation(null, contract);
                        GuideEntry entry = guide.actions().get(name);
                        List<CapabilityManagementQuery.ActionParameterProjection> params = documentation.parameters()
                                .stream().map(param -> new CapabilityManagementQuery.ActionParameterProjection(
                                        param.name(), param.type(), param.required(), param.min(), param.max(),
                                        param.unit(), param.values())).toList();
                        actions.add(new Action(name, "platform_contract", List.of(), false, false,
                                params, documentation.description(), entry == null ? null : entry.meaning(),
                                entry == null ? null : entry.whenToUse(), entry == null, params));
                    });
                    return new DeviceCatalog(deviceId, capabilities.online(deviceId), summary.schemaVersion(),
                            summary.commandSchemaHash(), actions);
                }).toList();
        return new Directory(guide.version(), deviceCatalogs);
    }

    private Guide loadGuide() {
        try (var input = new ClassPathResource("sdui/ai-action-guide.json").getInputStream()) {
            return objectMapper.readValue(input, Guide.class);
        } catch (IOException e) {
            throw new IllegalStateException("cannot load AI action guide", e);
        }
    }

    public record Directory(String guideVersion, List<DeviceCatalog> devices) {
        public Directory {
            devices = List.copyOf(devices);
        }
    }

    public record DeviceCatalog(String deviceId, boolean online, String capabilitySchemaVersion,
                                String capabilityHash, List<Action> actions) {
        public DeviceCatalog {
            actions = List.copyOf(actions);
        }
    }

    public record Action(String name, String source, List<String> usableIn, boolean usableInBinding,
                         boolean usableInRequest,
                         List<CapabilityManagementQuery.ActionParameterProjection> params,
                         String platformDescription, String meaning, String whenToUse,
                         boolean missingBusinessGuide,
                         List<CapabilityManagementQuery.ActionParameterProjection> parameters) {
        public Action {
            usableIn = usableIn == null ? List.of() : List.copyOf(usableIn);
            params = params == null ? List.of() : List.copyOf(params);
            parameters = parameters == null ? List.of() : List.copyOf(parameters);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Guide(String version, Map<String, GuideEntry> actions) {
        public Guide {
            version = version == null ? "1" : version;
            actions = actions == null ? Map.of() : Map.copyOf(new TreeMap<>(actions));
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record GuideEntry(String meaning, String whenToUse) { }
}
