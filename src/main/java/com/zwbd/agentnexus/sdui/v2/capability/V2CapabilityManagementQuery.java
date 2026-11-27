package com.zwbd.agentnexus.sdui.v2.capability;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceActionCatalog;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceActionCatalog.ParameterDocumentation;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/** Projects protocol-owned v2 capability state into management query results. */
@Component
@RequiredArgsConstructor
public class V2CapabilityManagementQuery implements CapabilityManagementQuery {

    private final CapabilityQueryService capabilities;
    private final DeviceActionCatalog actionCatalog;

    @Override
    public OverviewProjection overview() {
        CapabilityQueryService.CapabilityOverview overview = capabilities.overview();
        return new OverviewProjection(overview.deviceCount(), overview.onlineCount(), overview.syncedCount(),
                overview.cachedSchemaCount(), overview.boards().stream().map(this::boardProjection).toList());
    }

    @Override
    public SummaryProjection summary(String deviceId) {
        CapabilityQueryService.CapabilitySummary summary = capabilities.summary(deviceId);
        return new SummaryProjection(summary.deviceId(), summary.online(), summary.syncState(),
                summary.commandSchemaHash(), summary.uiSchemaHash(), summary.schemaSynced(), summary.board(),
                summary.protocolVersion(), summary.schemaVersion(), summary.actionCount(), summary.triggerCount(),
                schemaSurfaceProjection(summary.surface()));
    }

    @Override
    public Optional<SchemaDocument> schema(String deviceId) {
        return capabilities.schemaOf(deviceId).map(this::schemaProjection);
    }

    @Override
    public boolean online(String deviceId) {
        return capabilities.online(deviceId);
    }

    @Override
    public List<ActionProjection> actions(String deviceId) {
        return capabilities.actions(deviceId).stream()
                .map(action -> new ActionProjection(action.name(),
                        action.usableIn() == null ? List.of() : action.usableIn(),
                        action.usableInBinding(), action.usableInRequest(),
                        action.params() == null ? List.of() : action.params().stream()
                                .map(param -> new ActionParameterProjection(param.name(), param.type(),
                                        param.required(), param.min(), param.max(), null, param.values()))
                                .toList(), null, null))
                .toList();
    }

    @Override
    public List<ActionProjection> documentedActions(String deviceId) {
        return actionCatalog.deviceActions(capabilities.schemaOf(deviceId)
                        .map(V2CapabilityProjection::from).orElse(null)).stream()
                .map(action -> new ActionProjection(action.name(), action.usableIn(),
                        action.usableInBinding(), action.usableInRequest(),
                        projectParameters(action.params()), action.description(),
                        projectParameters(action.parameters())))
                .toList();
    }

    @Override
    public List<TriggerProjection> triggers(String deviceId) {
        return capabilities.triggers(deviceId).stream()
                .map(trigger -> new TriggerProjection(trigger.id(), trigger.source(),
                        trigger.configurable(), trigger.maxResponses()))
                .toList();
    }

    @Override
    public SyncProjection sync(String deviceId) {
        CapabilityQueryService.SyncStatus sync = capabilities.sync(deviceId);
        return new SyncProjection(sync.deviceId(), sync.online(), sync.state(), sync.protocolVersion(),
                sync.commandSchemaHash(), sync.uiSchemaHash(), sync.commandSchemaCached(),
                sync.uiSchemaCached(), sync.missingKind(), sync.failure(), sync.businessAllowed());
    }

    @Override
    public List<BoardProjection> boards() {
        return capabilities.boards().stream().map(this::boardProjection).toList();
    }

    @Override
    public Optional<BoardProjection> board(String board) {
        return capabilities.board(board).map(this::boardProjection);
    }

    @Override
    public BoardDeviceSelection boardDeviceSelection(String board) {
        CapabilityQueryService.BoardDeviceSelection selection = capabilities.boardDeviceSelection(board);
        return new BoardDeviceSelection(selection.boardFound(), selection.representativeDevice(), selection.online());
    }

    private BoardProjection boardProjection(CapabilityQueryService.BoardSummary board) {
        return new BoardProjection(board.board(), board.label(), board.deviceCount(), board.onlineCount(),
                board.syncedCount(), board.exampleDeviceIds(), board.actionCount(), board.triggerCount(),
                board.protocolVersion(), board.schemaVersion());
    }

    private List<ActionParameterProjection> projectParameters(
            List<ParameterDocumentation> parameters) {
        if (parameters == null) {
            return null;
        }
        return parameters.stream().map(parameter -> new ActionParameterProjection(
                parameter.name(), parameter.type(), parameter.required(), parameter.min(), parameter.max(),
                parameter.unit(), parameter.values())).toList();
    }

    private SchemaDocument schemaProjection(CapabilitySchemaV2 schema) {
        List<SchemaTrigger> triggers = schema.triggers() == null ? null : schema.triggers().stream()
                .map(trigger -> new SchemaTrigger(trigger.id(), trigger.source(),
                        trigger.configurable(), trigger.maxResponses())).toList();
        List<SchemaAction> actions = schema.actions() == null ? null : schema.actions().stream()
                .map(action -> new SchemaAction(action.name(), action.params() == null ? null
                        : action.params().stream().map(param -> new SchemaParameter(param.name(), param.type(),
                                param.required(), param.min(), param.max(), param.values())).toList(),
                        action.usableIn())).toList();
        return new SchemaDocument(schema.protocolVersion(), schema.schemaVersion(), schema.board(),
                triggers, actions, schemaSurfaceProjection(schema.surface()), schema.events());
    }

    private SchemaSurface schemaSurfaceProjection(CapabilitySchemaV2.Surface surface) {
        return surface == null ? null : new SchemaSurface(
                surface.screen() == null ? null : new SchemaScreen(surface.screen().width(),
                        surface.screen().height(), surface.screen().touch()),
                surface.ui() == null ? null : new SchemaUi(surface.ui().sectionTypes(),
                        surface.ui().viewModes(), surface.ui().menuNativeInput()),
                surface.image() == null ? null : new SchemaImage(surface.image().maxBytes()),
                surface.canvas() == null ? null : new SchemaCanvas(surface.canvas().resolutions(),
                        surface.canvas().colorBits(), surface.canvas().maxFps()),
                surface.audio() == null ? null : new SchemaAudio(surface.audio().formats(),
                        surface.audio().sampleRate(), surface.audio().maxBufferBytes()));
    }
}
