package com.zwbd.agentnexus.sdui.orchestration.diagnostics;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.zwbd.agentnexus.sdui.orchestration.compile.SceneCompiler;
import com.zwbd.agentnexus.sdui.orchestration.contract.ActionCatalog;
import com.zwbd.agentnexus.sdui.orchestration.catalog.CapabilityPackaging;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceActionCatalog;
import com.zwbd.agentnexus.sdui.orchestration.contract.ActionContract;
import com.zwbd.agentnexus.sdui.orchestration.contract.ContractEntry;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.orchestration.contract.DeviceCapabilityQuery;
import com.zwbd.agentnexus.sdui.orchestration.contract.ProviderRegistry;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.orchestration.ui.ScreenPlan;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiCatalog;
import com.zwbd.agentnexus.sdui.orchestration.ui.UiTemplateCatalog;
import com.zwbd.agentnexus.sdui.orchestration.validate.BusinessConfigChecker;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Read-only diagnostics and catalog projections for editable business definitions. */
@Service
@RequiredArgsConstructor
public class BusinessDiagnosticsService {

    private final BusinessDefinitionStore definitions;
    private final DeviceCapabilityQuery deviceCapabilities;
    private final UiTemplateCatalog sectionTypes;
    private final BusinessConfigChecker configValidator;
    private final ActionCatalog actionCatalog;
    private final ProviderRegistry providers;

    public record UiDiagnostics(String businessId, int revision, List<String> problems,
                                String initialUi, List<UiProjection> uis, List<String> orphans) { }
    public record UiProjection(String key, String owner, String template, Map<String, Object> fields,
                               boolean initial, List<String> referencedBy) { }
    public record ScreenDiagnostics(String businessId, int revision, List<String> problems,
                                    List<ScreenProjection> screens) { }
    public record ScreenProjection(String flowKey, String kind, String ui, String owner,
                                   boolean touchesScreen) { }
    public record CompileDiagnostics(String businessId, int revision, String role, String deviceId,
                                     boolean schemaSynced, int sceneCount, int bindingCount,
                                     List<ConfigProblem> problems, List<SceneProjection> scenes,
                                     List<PlatformStepProjection> platformSteps) { }
    public record SceneProjection(String id, String name, List<BindingProjection> bindings) { }
    public record BindingProjection(String trigger, String triggerKind, List<ResponseProjection> responses) { }
    public record ResponseProjection(String action, Map<String, Object> params) { }
    public record PlatformStepProjection(String kind, String flowKey, int stepIndex,
                                         String action, String reason) { }
    public record ValidationDiagnostics(String businessId, int revision, boolean ok, int errorCount,
                                        int warningCount, List<ConfigProblem> problems,
                                        BusinessConfigChecker.Facts facts) { }
    public record ActionsDiagnostics(String deviceId, boolean schemaSynced, int count,
                                     List<ActionProjection> actions) { }
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ActionProjection(String action, String role, String version, String source,
                                   Map<String, String> in, Map<String, String> out, Integer timeoutMs,
                                   List<String> errors, boolean idempotent, String description,
                                   List<DeviceActionCatalog.ParameterDocumentation> parameters,
                                   String parametersSource, List<String> usableIn) { }
    public record ProviderDiagnostics(ProviderRegistry.ProviderOverview providers) { }

    public Optional<UiDiagnostics> uis(String businessId) {
        return definitions.find(businessId).map(stored -> {
            UiCatalog.Compilation compilation = UiCatalog.compile(stored.definition(), sectionTypes);
            List<UiProjection> items = compilation.catalog().entries().stream().map(entry ->
                    new UiProjection(entry.key(), entry.owner() == null ? null : entry.owner().id(),
                            entry.template(), entry.fields(), entry.initial(), entry.referencedBy())).toList();
            return new UiDiagnostics(businessId, stored.revision(), compilation.messages(),
                    compilation.catalog().initial().map(UiCatalog.UiEntry::key).orElse(null), items,
                    compilation.catalog().orphans().stream().map(UiCatalog.UiEntry::key).toList());
        });
    }

    public Optional<ScreenDiagnostics> screens(String businessId) {
        return definitions.find(businessId).map(stored -> {
            ScreenPlan.Result result = ScreenPlan.compile(stored.definition());
            List<ScreenProjection> screens = result.plan().screens().values().stream().map(screen ->
                    new ScreenProjection(screen.flowKey(), screen.kind().name().toLowerCase(Locale.ROOT),
                            screen.uiKey(), screen.owner() == null ? null : screen.owner().id(),
                            screen.touchesScreen())).toList();
            return new ScreenDiagnostics(businessId, stored.revision(), result.messages(), screens);
        });
    }

    public Optional<CompileDiagnostics> compile(String businessId, String deviceId, String role) {
        return definitions.find(businessId).map(stored -> {
            DeviceRole targetRole = DeviceRole.fromId(role);
            DeviceCapabilities schema = deviceId == null ? null
                    : deviceCapabilities.capabilitiesOf(deviceId).orElse(null);
            TriggerCatalog.Compilation catalog = TriggerCatalog.compile(stored.definition());
            SceneCompiler.Result result = SceneCompiler.compile(
                    stored.definition(), catalog.catalog(), targetRole, schema);
            List<SceneProjection> scenes = result.scenes().stream().map(scene -> new SceneProjection(
                    scene.id(), scene.name(), scene.bindings().stream().map(binding -> new BindingProjection(
                            binding.name(), binding.kind().name().toLowerCase(Locale.ROOT),
                            binding.responses().stream().map(response -> new ResponseProjection(
                                    response.action(), response.params())).toList())).toList())).toList();
            List<PlatformStepProjection> platformSteps = result.platformSteps().stream().map(step ->
                    new PlatformStepProjection(step.kind().name().toLowerCase(Locale.ROOT), step.flowKey(),
                            step.stepIndex(), step.action() != null ? step.action()
                                    : (step.step() == null ? null : step.step().action()), step.reason())).toList();
            return new CompileDiagnostics(businessId, stored.revision(), targetRole.id(), deviceId,
                    schema != null, result.sceneCount(), result.bindingCount(),
                    result.problems(),
                    scenes, platformSteps);
        });
    }

    public Optional<ValidationDiagnostics> validate(String businessId, int occupiedLocal, int occupiedTarget) {
        return definitions.find(businessId).map(stored -> {
            BusinessConfigChecker.Result result = configValidator.check(stored.definition(),
                    BusinessConfigChecker.Context.withOccupancy(occupiedLocal, occupiedTarget));
            return new ValidationDiagnostics(businessId, stored.revision(), result.ok(), result.errors().size(),
                    result.warnings().size(), result.problems(), result.facts());
        });
    }

    public ValidationDiagnostics validateDraft(String businessId, Map<String, Object> payload,
                                                int occupiedLocal, int occupiedTarget) {
        var source = new LinkedHashMap<>(payload);
        source.put("id", businessId);
        var definition = com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec.fromMap(source);
        BusinessConfigChecker.Result result = configValidator.check(definition,
                BusinessConfigChecker.Context.withOccupancy(occupiedLocal, occupiedTarget));
        return new ValidationDiagnostics(businessId, 0, result.ok(), result.errors().size(),
                result.warnings().size(), result.problems(), result.facts());
    }

    public ActionsDiagnostics actions(String deviceId) {
        DeviceCapabilities schema = deviceId == null ? null
                : deviceCapabilities.capabilitiesOf(deviceId).orElse(null);
        List<ContractEntry> entries = actionCatalog.catalogFor(schema).stream()
                .filter(entry -> CapabilityPackaging.directCommandVisible(entry.action(), true)
                        || CapabilityPackaging.businessRecipes(schema).contains(entry.action()))
                .toList();
        return new ActionsDiagnostics(deviceId, schema != null, entries.size(),
                entries.stream().map(entry -> contractEntryProjection(schema, entry)).toList());
    }

    public Optional<ActionProjection> action(String action, String deviceId) {
        DeviceCapabilities schema = deviceId == null ? null
                : deviceCapabilities.capabilitiesOf(deviceId).orElse(null);
        if (!CapabilityPackaging.directCommandVisible(action, true)
                && !CapabilityPackaging.businessRecipes(schema).contains(action)) {
            return Optional.empty();
        }
        return actionCatalog.entryOf(schema, action).map(entry -> contractEntryProjection(schema, entry));
    }

    public ProviderDiagnostics providers() {
        return new ProviderDiagnostics(providers.overview());
    }

    private ActionProjection contractEntryProjection(DeviceCapabilities schema, ContractEntry entry) {
        ActionContract contract = entry.contract();
        Map<String, String> in = contract.in().entrySet().stream().collect(java.util.stream.Collectors.toMap(
                Map.Entry::getKey, e -> e.getValue().id(), (a, b) -> a, LinkedHashMap::new));
        Map<String, String> out = contract.out().entrySet().stream().collect(java.util.stream.Collectors.toMap(
                Map.Entry::getKey, e -> e.getValue().id(), (a, b) -> a, LinkedHashMap::new));
        DeviceActionCatalog.ActionDocumentation documentation = actionCatalog.documentation(schema, entry);
        return new ActionProjection(contract.action(), contract.role(), contract.version(), entry.source().id(),
                in, out, contract.timeoutMs(), contract.errors(), contract.idempotent(),
                documentation.description(), documentation.parameters(), documentation.parametersSource(),
                documentation.usableIn());
    }
}
