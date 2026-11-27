package com.zwbd.agentnexus.sdui.v2.capability;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.v2.protocol.ProtocolException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SchemaStreamAssemblerTest {

    private final SchemaStreamAssembler assembler = new SchemaStreamAssembler(new ObjectMapper());

    @Test
    void assemblesAndVerifiesSchemaSplitAcrossSequentialChunks() {
        byte[] first = "{\"ok\":".getBytes(StandardCharsets.UTF_8);
        byte[] second = "true}".getBytes(StandardCharsets.UTF_8);
        byte[] raw = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        String hash = CapabilityHash.sha256Hex(raw);
        assembler.begin("device-1", SchemaKind.COMMAND, hash, raw.length, 2);

        assertTrue(assembler.append("device-1", chunk(0, first)));
        assertTrue(assembler.append("device-1", chunk(1, second)));
        TerminalSchema result = assembler.finish("device-1", SchemaKind.COMMAND, hash);

        assertEquals(raw.length, result.raw().length);
        assertEquals(true, result.json().get("ok").asBoolean());
        assertFalse(assembler.pendingKind("device-1").isPresent());
    }

    @Test
    void rejectsOversizedSchemaBeforeCreatingPendingStream() {
        assertThrows(ProtocolException.class, () -> assembler.begin("device-1", SchemaKind.COMMAND,
                "0".repeat(64), SchemaStreamAssembler.MAX_SCHEMA_BYTES + 1, 1));

        assertFalse(assembler.pendingKind("device-1").isPresent());
    }

    @Test
    void rejectsImpossibleChunkCountBeforeCreatingPendingStream() {
        assertThrows(ProtocolException.class, () -> assembler.begin("device-1", SchemaKind.COMMAND,
                "0".repeat(64), 2, 3));

        assertFalse(assembler.pendingKind("device-1").isPresent());
    }

    @Test
    void outOfOrderChunkDiscardsTheIncompleteStream() {
        assembler.begin("device-1", SchemaKind.COMMAND, "0".repeat(64), 4, 2);

        assertThrows(ProtocolException.class,
                () -> assembler.append("device-1", chunk(1, new byte[]{'{', '}'})));

        assertFalse(assembler.pendingKind("device-1").isPresent());
        assertThrows(ProtocolException.class,
                () -> assembler.finish("device-1", SchemaKind.COMMAND, "0".repeat(64)));
    }

    @Test
    void rejectsDeclaredLengthOverrunImmediatelyAndDiscardsStream() {
        assembler.begin("device-1", SchemaKind.COMMAND, "0".repeat(64), 2, 2);
        assembler.append("device-1", chunk(0, new byte[]{'{', '}'}));

        assertThrows(ProtocolException.class,
                () -> assembler.append("device-1", chunk(1, new byte[]{'x'})));

        assertFalse(assembler.pendingKind("device-1").isPresent());
    }

    @Test
    void rejectsEmptyChunkInsteadOfCountingItTowardDeclaredChunkTotal() {
        assembler.begin("device-1", SchemaKind.COMMAND, "0".repeat(64), 2, 1);

        assertThrows(ProtocolException.class,
                () -> assembler.append("device-1", new byte[]{0, 0, 0}));
        assertFalse(assembler.pendingKind("device-1").isPresent());
    }

    @Test
    void preservesOriginalWhitespaceAndUtf8BytesAcrossChunkBoundaries() {
        byte[] raw = "{ \r\n  \"标题\" : \"状态\", \"value\" : 1 }".getBytes(StandardCharsets.UTF_8);
        String hash = CapabilityHash.sha256Hex(raw);
        assembler.begin("device-1", SchemaKind.COMMAND, hash, raw.length, raw.length);
        for (int index = 0; index < raw.length; index++) assembler.append("device-1", chunk(index, new byte[]{raw[index]}));
        var result = assembler.finish("device-1", SchemaKind.COMMAND, hash);
        org.junit.jupiter.api.Assertions.assertArrayEquals(raw, result.raw());
        assertEquals("状态", result.json().path("标题").asText());
    }

    @Test
    void rejectsAHashComputedFromReserializedJsonInsteadOfTheTransferredBytes() throws Exception {
        byte[] raw = "{ \"value\" : 1 }".getBytes(StandardCharsets.UTF_8);
        var mapper = new ObjectMapper();
        String canonicalHash = CapabilityHash.sha256Hex(mapper.writeValueAsBytes(mapper.readTree(raw)));
        assembler.begin("device-1", SchemaKind.COMMAND, canonicalHash, raw.length, 1);
        assembler.append("device-1", chunk(0, raw));
        assertThrows(ProtocolException.class, () -> assembler.finish("device-1", SchemaKind.COMMAND, canonicalHash));
        assertFalse(assembler.pendingKind("device-1").isPresent());
    }

    private static byte[] chunk(int sequence, byte[] bytes) {
        byte[] payload = new byte[3 + bytes.length];
        payload[0] = 0;
        payload[1] = (byte) (sequence >>> 8);
        payload[2] = (byte) sequence;
        System.arraycopy(bytes, 0, payload, 3, bytes.length);
        return payload;
    }
}
