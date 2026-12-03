package com.zwbd.agentnexus.sdui.v2.local;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** All SQL predicates include the owning user; files use server-generated identities. */
@Repository
@RequiredArgsConstructor
public class LocalRecordingStore {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public record Recording(String id, JsonNode snapshot, String downloadState, String error, String fileId) {}
    public record Segment(
            int index, String hash, long size, long sampleOffset, long samples, long durable, boolean verified) {}
    public JsonNode json(String value) {
        try {
            return mapper.readTree(value);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("invalid persisted JSON", e);
        }
    }
    public boolean knownToOtherOwner(String user, String device, String id) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM sdui_local_recording WHERE device_id=? AND recording_id=? AND user_id<>?",
                Integer.class, device, id, user);
        return count != null && count > 0;
    }
    public boolean mayImport(String user, String device, String id) {
        jdbc.update("INSERT INTO sdui_local_device_owner(device_id,first_user_id) VALUES (?,?) ON CONFLICT DO NOTHING",
                device, user);
        Integer other = jdbc.queryForObject(
                "SELECT count(*) FROM sdui_local_recording WHERE device_id=? AND recording_id=? AND user_id<>?",
                Integer.class, device, id, user);
        if (other != null && other > 0)
            return false;
        Integer allowed = jdbc.queryForObject(
                "SELECT count(*) FROM sdui_local_device_owner WHERE device_id=? AND (first_user_id=? OR EXISTS(SELECT "
                + "1 FROM sdui_local_recording WHERE user_id=? AND device_id=? AND recording_id=?))",
                Integer.class, device, user, user, device, id);
        return allowed != null && allowed > 0;
    }
    public void create(String user, String device, String id, JsonNode initial) {
        jdbc.update("INSERT INTO sdui_local_recording(user_id,device_id,recording_id,file_id,snapshot) VALUES "
                    + "(?,?,?,?,?::jsonb) ON CONFLICT DO NOTHING",
                user, device, id, UUID.randomUUID().toString(), initial.toString());
    }
    public void observe(String user, String device, JsonNode snapshot) {
        String id = snapshot.path("recording_id").asText();
        create(user, device, id, snapshot);
        JsonNode old = get(user, device, id).snapshot();
        if (old.has("revision") && old.path("revision").asLong() == snapshot.path("revision").asLong()
                && !old.equals(snapshot))
            throw new IllegalStateException("recording_revision_conflict");
        jdbc.update("UPDATE sdui_local_recording SET snapshot=?::jsonb,revision=?,updated_at=now() WHERE user_id=? AND "
                    + "device_id=? AND recording_id=? AND revision<?",
                snapshot.toString(), snapshot.path("revision").longValue(), user, device, id,
                snapshot.path("revision").longValue());
    }
    public Recording get(String user, String device, String id) {
        return jdbc
                .query("SELECT * FROM sdui_local_recording WHERE user_id=? AND device_id=? AND recording_id=?",
                        (rs, n)
                                -> new Recording(rs.getString("recording_id"), json(rs.getString("snapshot")),
                                        rs.getString("download_state"), rs.getString("download_error"),
                                        rs.getString("file_id")),
                        user, device, id)
                .stream()
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("recording_not_found"));
    }
    public List<Recording> list(String user, String device, String after, int limit) {
        return jdbc.query("SELECT * FROM sdui_local_recording WHERE user_id=? AND device_id=? AND recording_id>? ORDER "
                          + "BY recording_id LIMIT ?",
                (rs, n)
                        -> new Recording(rs.getString("recording_id"), json(rs.getString("snapshot")),
                                rs.getString("download_state"), rs.getString("download_error"),
                                rs.getString("file_id")),
                user, device, after, limit);
    }
    public void segment(String user, String device, String id, Segment s) {
        jdbc.update("INSERT INTO "
                    + "sdui_local_segment(user_id,device_id,recording_id,segment_index,sha256,size,sample_offset,"
                    + "sample_count) VALUES (?,?,?,?,?,?,?,?) ON CONFLICT DO NOTHING",
                user, device, id, s.index, s.hash, s.size, s.sampleOffset, s.samples);
        Segment old = segments(user, device, id).stream().filter(v -> v.index == s.index).findFirst().orElseThrow();
        if (!old.hash.equals(s.hash) || old.size != s.size || old.sampleOffset != s.sampleOffset
                || old.samples != s.samples)
            throw new IllegalStateException("segment_identity_changed");
    }
    public List<Segment> segments(String user, String device, String id) {
        return jdbc.query("SELECT * FROM sdui_local_segment WHERE user_id=? AND device_id=? AND recording_id=? ORDER "
                          + "BY segment_index",
                (rs, n)
                        -> new Segment(rs.getInt("segment_index"), rs.getString("sha256"), rs.getLong("size"),
                                rs.getLong("sample_offset"), rs.getLong("sample_count"), rs.getLong("durable_offset"),
                                rs.getBoolean("verified")),
                user, device, id);
    }
    public void progress(String user, String device, String id, int index, long offset, boolean verified) {
        jdbc.update("UPDATE sdui_local_segment SET durable_offset=?,verified=? WHERE user_id=? AND device_id=? AND "
                    + "recording_id=? AND segment_index=?",
                offset, verified, user, device, id, index);
    }
    public void state(String user, String device, String id, String state, String error) {
        jdbc.update("UPDATE sdui_local_recording SET download_state=?,download_error=?,updated_at=now() WHERE "
                    + "user_id=? AND device_id=? AND recording_id=?",
                state, error, user, device, id);
    }
    public List<String[]> pending() {
        return jdbc.query("SELECT user_id,device_id,recording_id FROM sdui_local_recording WHERE download_state IN "
                          + "('queued','receiving') ORDER BY updated_at LIMIT 32",
                (rs, n) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)});
    }
    public List<String> observedDevices() {
        return jdbc.queryForList(
                "SELECT DISTINCT device_id FROM sdui_local_recording ORDER BY device_id LIMIT 256", String.class);
    }
    public boolean lease(String device, String owner) {
        return jdbc.update("INSERT INTO sdui_local_device_lease(device_id,owner,expires_at) VALUES (?,?,now()+interval "
                           + "'60 seconds') ON CONFLICT(device_id) DO UPDATE SET "
                           + "owner=excluded.owner,expires_at=excluded.expires_at WHERE "
                           + "sdui_local_device_lease.expires_at<now()",
                       device, owner)
                == 1;
    }
    public boolean renew(String device, String owner) {
        return jdbc.update("UPDATE sdui_local_device_lease SET expires_at=now()+interval '60 seconds' WHERE "
                           + "device_id=? AND owner=? AND expires_at>now()",
                       device, owner)
                == 1;
    }
    public void release(String device, String owner) {
        jdbc.update("DELETE FROM sdui_local_device_lease WHERE device_id=? AND owner=?", device, owner);
    }
}
