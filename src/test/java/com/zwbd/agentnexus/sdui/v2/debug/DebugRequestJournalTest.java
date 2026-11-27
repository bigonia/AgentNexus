package com.zwbd.agentnexus.sdui.v2.debug;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Request journal is an in-memory, bounded debug view. */
class DebugRequestJournalTest {

    private final DebugRequestJournal hub = new DebugRequestJournal();

    @Test
    @DisplayName("日志最新在前，并按 requestId 可查")
    void journalIsNewestFirst() {
        hub.record("dev-1", entry("r1", "system.reboot"));
        hub.record("dev-1", entry("r2", "system.volume.set"));

        var journal = hub.journal("dev-1", 10);

        assertEquals(2, journal.size());
        assertEquals("r2", journal.get(0).requestId());
        assertEquals("r1", journal.get(1).requestId());
        assertEquals("system.volume.set", hub.entry("dev-1", "r2").orElseThrow().name());
        assertTrue(hub.entry("dev-1", "nope").isEmpty());
    }

    @Test
    @DisplayName("日志有上限，且按设备隔离")
    void journalIsBoundedAndPerDevice() {
        for (int i = 0; i < 250; i++) hub.record("dev-1", entry("r" + i, "system.reboot"));
        hub.record("dev-2", entry("other", "system.reboot"));

        var dev1 = hub.journal("dev-1", 500);
        assertEquals(200, dev1.size());
        assertEquals("r249", dev1.get(0).requestId());
        assertEquals(1, hub.journal("dev-2", 10).size());
        assertTrue(hub.journal("dev-3", 10).isEmpty());
    }

    @Test
    @DisplayName("没有记录时日志为空")
    void journalWithoutDataIsEmpty() {
        assertTrue(hub.journal("dev-1", 10).isEmpty());
        assertTrue(hub.journal("dev-1", 0).isEmpty());
    }

    @Test
    @DisplayName("请求日志保持既有 JSON 结构")
    void journalEntrySerializesItsEstablishedShape() {
        JsonNode json = new ObjectMapper().valueToTree(entry("r1", "system.reboot"));
        assertEquals("r1", json.get("requestId").asText());
        assertEquals("system.reboot", json.get("name").asText());
        assertTrue(json.get("params").isEmpty());
        assertEquals("2026-09-25T00:00:00Z", json.get("at").asText());
        assertFalse(json.has("error"));
        assertFalse(json.has("detail"));
    }

    private DebugJournalEntry entry(String requestId, String name) {
        return new DebugJournalEntry(requestId, name, Map.of(), true, null, true, null,
                Instant.parse("2026-09-25T00:00:00Z").toString());
    }
}
