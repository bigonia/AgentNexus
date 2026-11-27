package com.zwbd.agentnexus.sdui.capability.contract;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Application query contract for negotiated device capability management. */
public interface CapabilityManagementQuery {
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ActionParameterProjection(String name, String type, Boolean required,
                                     Integer min, Integer max, String unit,
                                     @JsonInclude(JsonInclude.Include.NON_EMPTY) List<?> values) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ActionProjection(String name, List<String> usableIn, boolean usableInBinding,
                            boolean usableInRequest, List<ActionParameterProjection> params,
                            String description, List<ActionParameterProjection> parameters) {}

    record TriggerProjection(String id, String source, boolean configurable, Integer maxResponses) {}

    record SyncProjection(String deviceId, boolean online, String state, String protocolVersion,
                          String commandSchemaHash, String uiSchemaHash,
                          boolean commandSchemaCached, boolean uiSchemaCached,
                          String missingKind, String failure, boolean businessAllowed) {}

    record SummaryProjection(String deviceId, boolean online, String syncState,
                             String commandSchemaHash, String uiSchemaHash, boolean schemaSynced,
                             String board, String protocolVersion, String schemaVersion,
                             int actionCount, int triggerCount, SchemaSurface surface) {}

    record BoardProjection(String board, String label, int deviceCount, int onlineCount, int syncedCount,
                           List<String> exampleDeviceIds, int actionCount, int triggerCount,
                           String protocolVersion, String schemaVersion) {}

    record OverviewProjection(int deviceCount, long onlineCount, long syncedCount,
                              int cachedSchemaCount, List<BoardProjection> boards) {}

    record ActionCatalogProjection(String deviceId, boolean online, List<ActionProjection> actions) { }

    record TriggerCatalogProjection(String deviceId, boolean online, List<TriggerProjection> triggers) { }

    record BoardActionCatalogProjection(String board, String exampleDeviceId, boolean online,
                                        List<ActionProjection> actions) { }

    record BoardTriggerCatalogProjection(String board, String exampleDeviceId, boolean online,
                                         List<TriggerProjection> triggers) { }

    record BoardDeviceSelection(boolean boardFound, Optional<String> representativeDevice, boolean online) {
        public BoardDeviceSelection {
            representativeDevice = representativeDevice == null ? Optional.empty() : representativeDevice;
        }
    }

    record SchemaDocument(String protocolVersion, String schemaVersion, String board,
                          List<SchemaTrigger> triggers, List<SchemaAction> actions, SchemaSurface surface,
                          List<String> events) { }
    record SchemaTrigger(String id, String source, boolean configurable, Integer maxResponses) { }
    record SchemaParameter(String name, String type, boolean required, Integer min, Integer max,
                           List<String> values) { }
    record SchemaAction(String name, List<SchemaParameter> params, List<String> usableIn) { }
    record SchemaSurface(SchemaScreen screen, SchemaUi ui, SchemaImage image,
                         SchemaCanvas canvas, SchemaAudio audio) { }
    record SchemaScreen(int width, int height, boolean touch) { }
    record SchemaUi(List<String> sectionTypes, List<String> viewModes, Map<String, String> menuNativeInput) { }
    record SchemaImage(Integer maxBytes) { }
    record SchemaCanvas(List<String> resolutions, List<Integer> colorBits, Integer maxFps) { }
    record SchemaAudio(List<String> formats, Integer sampleRate, Integer maxBufferBytes) { }

    OverviewProjection overview();

    SummaryProjection summary(String deviceId);

    Optional<SchemaDocument> schema(String deviceId);

    boolean online(String deviceId);

    List<ActionProjection> actions(String deviceId);

    List<ActionProjection> documentedActions(String deviceId);

    List<TriggerProjection> triggers(String deviceId);

    SyncProjection sync(String deviceId);

    List<BoardProjection> boards();

    Optional<BoardProjection> board(String board);

    BoardDeviceSelection boardDeviceSelection(String board);
}
