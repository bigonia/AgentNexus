package com.zwbd.agentnexus.sdui.v2.capability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilitySnapshotPort;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class V2CapabilitySnapshotAdapterTest {

    @Test
    void readsPersistedRawBytesWithoutReserializingThem() {
        CapabilitySnapshotPort snapshots = mock(CapabilitySnapshotPort.class);
        V2CapabilitySnapshotAdapter adapter = new V2CapabilitySnapshotAdapter(snapshots);
        byte[] raw = "{ \"x\" : 1 }".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        when(snapshots.find("command", "hash-a")).thenReturn(Optional.of(
                new CapabilitySnapshotPort.Snapshot("command", "hash-a", raw)));

        TerminalSchema restored = adapter.find(SchemaKind.COMMAND, "hash-a").orElseThrow();

        assertEquals(SchemaKind.COMMAND, restored.kind());
        assertArrayEquals(raw, restored.raw());
    }

    @Test
    void storesOnlyOpaqueKindHashAndRawBytes() {
        CapabilitySnapshotPort snapshots = mock(CapabilitySnapshotPort.class);
        V2CapabilitySnapshotAdapter adapter = new V2CapabilitySnapshotAdapter(snapshots);
        byte[] raw = "{\"x\":1}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        TerminalSchema schema;
        try {
            schema = new TerminalSchema(SchemaKind.UI, "hash-b", raw, new ObjectMapper().readTree(raw));
        } catch (Exception e) {
            throw new AssertionError(e);
        }

        adapter.save(schema);

        verify(snapshots).save(new CapabilitySnapshotPort.Snapshot("ui", "hash-b", raw));
    }
}
