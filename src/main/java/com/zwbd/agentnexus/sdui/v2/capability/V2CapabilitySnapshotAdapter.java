package com.zwbd.agentnexus.sdui.v2.capability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilitySnapshotPort;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Optional;

/** Maps the v2 schema model to the protocol-neutral capability snapshot persistence port. */
@Component
public class V2CapabilitySnapshotAdapter implements CapabilitySnapshotStore {

    private static final Logger log = LoggerFactory.getLogger(V2CapabilitySnapshotAdapter.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final CapabilitySnapshotPort snapshots;

    public V2CapabilitySnapshotAdapter(CapabilitySnapshotPort snapshots) {
        this.snapshots = snapshots;
    }

    @Override
    public Optional<TerminalSchema> find(SchemaKind kind, String hash) {
        if (kind == null || hash == null || hash.isBlank()) {
            return Optional.empty();
        }
        return snapshots.find(kind.wireName(), hash).flatMap(snapshot -> {
            byte[] raw = snapshot.raw();
            if (raw == null || raw.length == 0) {
                return Optional.empty();
            }
            Optional<SchemaKind> storedKind = SchemaKind.fromWire(snapshot.kind());
            if (storedKind.isEmpty()) {
                log.warn("能力快照的 kind 无法识别，已忽略: kind={}, hash={}", snapshot.kind(), snapshot.hash());
                return Optional.empty();
            }
            JsonNode json;
            try {
                json = MAPPER.readTree(raw);
            } catch (Exception e) {
                log.warn("能力快照内容无法解析，已忽略: kind={}, hash={}", snapshot.kind(), snapshot.hash(), e);
                return Optional.empty();
            }
            TerminalSchema schema = new TerminalSchema(storedKind.get(), snapshot.hash(), raw, json);
            return schema.isValid() ? Optional.of(schema) : Optional.empty();
        });
    }

    @Override
    public void save(TerminalSchema schema) {
        if (schema == null || !schema.isValid()) {
            return;
        }
        snapshots.save(new CapabilitySnapshotPort.Snapshot(
                schema.kind().wireName(), schema.hash(), schema.raw()));
    }
}
