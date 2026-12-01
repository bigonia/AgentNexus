package com.zwbd.agentnexus.sdui.v2.transport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.capability.SchemaKind;
import com.zwbd.agentnexus.sdui.v2.capability.TerminalSchema;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class SchemaVersionNegotiationTest {
    private final CapabilityRegistryV2 capabilities = mock(CapabilityRegistryV2.class);
    private final PlatformRequestService requests = mock(PlatformRequestService.class);
    private final V2SessionBootstrapService bootstrap = new V2SessionBootstrapService(capabilities,
            new com.zwbd.agentnexus.sdui.v2.capability.SchemaStreamAssembler(new ObjectMapper()),
            null, null, requests, null, null, null, null,
            new com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties(), null);

    private void declare(int command, int ui) {
        var mapper = new ObjectMapper();
        when(capabilities.missingKind("device")).thenReturn(Optional.empty());
        when(capabilities.readinessOf("device")).thenReturn(CapabilityRegistryV2.Readiness.SCHEMA_PENDING);
        when(capabilities.declaredHashOf("device", SchemaKind.COMMAND)).thenReturn(Optional.of("a".repeat(64)));
        when(capabilities.declaredHashOf("device", SchemaKind.UI)).thenReturn(Optional.of("b".repeat(64)));
        when(capabilities.rawSchemaFor("device", SchemaKind.COMMAND)).thenReturn(Optional.of(new TerminalSchema(
                SchemaKind.COMMAND, "a".repeat(64), new byte[]{1}, mapper.createObjectNode().put("command_schema_version", command))));
        when(capabilities.rawSchemaFor("device", SchemaKind.UI)).thenReturn(Optional.of(new TerminalSchema(
                SchemaKind.UI, "b".repeat(64), new byte[]{1}, mapper.createObjectNode().put("ui_schema_version", ui))));
    }

    @Test void acknowledgesCurrentTerminalSchemas() {
        declare(13, 8);
        when(requests.send(eq("device"), eq(V2Names.DEVICE_SCHEMAS_READY), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        bootstrap.onHello("device", "lcd085.v3", "a".repeat(64), "b".repeat(64));
        verify(capabilities).markReadySent("device");
        verify(requests).send("device", V2Names.DEVICE_SCHEMAS_READY,
                Map.of("command_hash", "a".repeat(64), "ui_hash", "b".repeat(64)));
        verify(capabilities, never()).markFailed(anyString(), anyString());
    }

    @Test void reportsBothExpectedAndReportedVersionsForOldSchemas() {
        declare(13, 7);
        bootstrap.onHello("device", "lcd085.v3", "a".repeat(64), "b".repeat(64));
        verify(capabilities).markFailed("device", "Schema 版本不匹配：平台支持 Command Schema 13 / UI Schema 8，终端上报 13 / 7");
        verifyNoInteractions(requests);
    }
}
