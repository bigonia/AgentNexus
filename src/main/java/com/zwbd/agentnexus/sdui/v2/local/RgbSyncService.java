package com.zwbd.agentnexus.sdui.v2.local;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.resource.SdEventAwaiter;
import com.zwbd.agentnexus.sdui.v2.session.*;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** One durable desired effect per device, retained independently of websocket sessions. */
@Service
@RequiredArgsConstructor
public class RgbSyncService implements V2Contexts.EventSink {
    private final JdbcTemplate jdbc;
    private final LocalRecordingStore json;
    private final OwnedDeviceQuery devices;
    private final DeviceTenantScope tenants;
    private final DeviceConnectionRegistry connections;
    private final SdCommandService commands;
    private final SdEventAwaiter awaiter;
    private final DeviceTimeService time;
    private final Object[] locks=java.util.stream.IntStream.range(0,64).mapToObj(i->new Object()).toArray();
    private Object lock(String device){return locks[Math.floorMod(device.hashCode(),locks.length)];}
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    private final ExecutorService worker =
            new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(32), r -> {
                var t = new Thread(r, "rgb-sync-recovery");
                t.setDaemon(true);
                return t;
            }, new ThreadPoolExecutor.AbortPolicy());
    @Override
    public List<String> names() {
        return List.of("feedback.rgb.sync.state");
    }
    @Override
    public void onEvent(V2Contexts.EventContext e) {
        if(e.body()==null||!e.body().isObject())return;
        awaiter.onEvent(e);
        String owner = tenants.ownerOf(e.deviceId());
        if (owner == null || !connections.isCurrent(e.deviceId(), e.generation()))
            return;
        jdbc.update("UPDATE sdui_rgb_sync_effect SET observation=?::jsonb WHERE user_id=? AND device_id=? AND "
                    + "effect_id=? AND revision=?",
                e.body().toString(), owner, e.deviceId(), e.body().path("effect_id").asText(),
                e.body().path("revision").asLong());
        if("time_discontinuity".equals(e.body().path("error").asText()))
            jdbc.update("UPDATE sdui_rgb_sync_effect SET stopped=true WHERE user_id=? AND device_id=? AND effect_id=? AND revision=?",
                    owner,e.deviceId(),e.body().path("effect_id").asText(),e.body().path("revision").asLong());
    }
    @EventListener public void clockDiscontinuity(DeviceTimeService.ClockDiscontinuity event) {
        var devicesToStop=jdbc.query("SELECT user_id,device_id,effect_id,revision FROM sdui_rgb_sync_effect WHERE NOT stopped",
                (rs,n)->new Object[]{rs.getString(1),rs.getString(2),rs.getString(3),rs.getLong(4)});
        for(Object[] effect:devicesToStop){
            jdbc.update("UPDATE sdui_rgb_sync_effect SET stopped=true WHERE user_id=? AND device_id=? AND effect_id=? AND revision=?",effect);
            try {worker.execute(()->tenants.runWith((String)effect[1],()->{
                if(Objects.equals(effect[0],tenants.ownerOf((String)effect[1])))
                    apply((String)effect[1],"feedback.rgb.sync.stop",Map.of("effect_id",effect[2],"revision",effect[3]));
            }));}catch(RejectedExecutionException ignored){}
        }
    }
    private String user(String device) {
        if (devices.findOwned(device).isEmpty())
            throw new IllegalArgumentException("device_not_found");
        return GlobalContext.getUserId();
    }
    public JsonNode set(String device,ObjectNode body){synchronized(lock(device)){return setLocked(device,body);}}
    private JsonNode setLocked(String device, ObjectNode body) {
        String user = user(device);
        validate(body);
        int updated = jdbc.update(
                "INSERT INTO sdui_rgb_sync_effect(user_id,device_id,effect_id,revision,desired) VALUES "
                + "(?,?,?,?,?::jsonb) ON CONFLICT(user_id,device_id) DO UPDATE SET "
                + "effect_id=excluded.effect_id,revision=excluded.revision,desired=excluded.desired,stopped=false,"
                + "observation=null,updated_at=now() WHERE sdui_rgb_sync_effect.effect_id<>excluded.effect_id OR "
                + "(sdui_rgb_sync_effect.revision<excluded.revision) OR "
                + "(sdui_rgb_sync_effect.revision=excluded.revision AND sdui_rgb_sync_effect.desired=excluded.desired "
                + "AND NOT sdui_rgb_sync_effect.stopped)",
                user, device, body.path("effect_id").asText(), body.path("revision").asLong(), body.toString());
        if (updated != 1)
            throw new IllegalStateException("revision_conflict");
        return apply(device, "feedback.rgb.sync.set", body);
    }
    public JsonNode status(String device) {
        user(device);
        return apply(device, "feedback.rgb.sync.status", null);
    }
    public JsonNode desired(String device) {
        String user = user(device);
        return jdbc
                .query("SELECT desired,stopped,observation FROM sdui_rgb_sync_effect WHERE user_id=? AND device_id=?",
                        (rs, n)
                                -> {
                            ObjectNode node = (ObjectNode) json.json(rs.getString(1));
                            node.put("stopped", rs.getBoolean(2));
                            node.set("observation", rs.getString(3) == null ? null : json.json(rs.getString(3)));
                            return (JsonNode) node;
                        },
                        user, device)
                .stream()
                .findFirst()
                .orElse(null);
    }
    public JsonNode stop(String device,String id,long revision){synchronized(lock(device)){return stopLocked(device,id,revision);}}
    private JsonNode stopLocked(String device, String id, long revision) {
        String user = user(device);
        LocalRecordingService.recordingId(id);
        int updated = jdbc.update("UPDATE sdui_rgb_sync_effect SET stopped=true,updated_at=now() WHERE user_id=? AND "
                                  + "device_id=? AND effect_id=? AND revision=?",
                user, device, id, revision);
        if (updated != 1)
            throw new IllegalStateException("effect_mismatch");
        return apply(device, "feedback.rgb.sync.stop", Map.of("effect_id", id, "revision", revision));
    }
    private JsonNode apply(String device, String name, Object body) {
        var result = commands.execute(device, name, body, "feedback.rgb.sync.state", null, 10000).join();
        if (!result.completed())
            throw new IllegalStateException(result.error());
        return result.event();
    }
    static void validate(ObjectNode b) {
        LocalRecordingService.recordingId(b.path("effect_id").asText());
        LocalRecordingService.integer(b, "revision", 1, 9_007_199_254_740_991L);
        long start = LocalRecordingService.integer(b, "start_at_utc_ms", 0, 9_007_199_254_740_991L);
        if (start > System.currentTimeMillis() + 600000)
            throw new IllegalArgumentException("start_too_far");
        if (!b.has("stop_at_utc_ms"))
            b.putNull("stop_at_utc_ms");
        if (!b.path("stop_at_utc_ms").isNull()
                && LocalRecordingService.integer(b, "stop_at_utc_ms", start + 1, 9_007_199_254_740_991L)
                        <= System.currentTimeMillis())
            throw new IllegalArgumentException("expired_effect");
        JsonNode e = b.path("effect");
        String kind = e.path("kind").asText();
        if ("resource".equals(kind)) {
            if (!e.path("sha256").asText().matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("invalid_sha256");
        } else if (Set.of("blink", "breathe").contains(kind)) {
            for (String key : List.of("r", "g", "b")) LocalRecordingService.integer(e, key, 0, 255);
            LocalRecordingService.integer(e, "brightness", 0, 100);
            LocalRecordingService.integer(e, "period_ms", 200, 60000);
        } else
            throw new IllegalArgumentException("invalid_effect");
    }
    @EventListener
    public void ready(DeviceRuntimeReadyEvent e) {
        schedule(e.deviceId());
    }
    @Scheduled(fixedDelay = 30000)
    public void recover() {
        jdbc.queryForList("SELECT device_id FROM sdui_rgb_sync_effect WHERE NOT stopped ORDER BY updated_at LIMIT 256",
                    String.class)
                .forEach(this::schedule);
    }
    private void schedule(String device) {
        if (!connections.isOnline(device) || !active.add(device))
            return;
        try {
            worker.execute(() -> {
                try {
                    tenants.runWith(device, () -> restore(device));
                } catch (RuntimeException ignored) {
                } finally {
                    active.remove(device);
                }
            });
        } catch (RejectedExecutionException e) {
            active.remove(device);
        }
    }
    private void restore(String device){synchronized(lock(device)){restoreLocked(device);}}
    private void restoreLocked(String device) {
        String user = tenants.ownerOf(device);
        if (user == null)
            return;
        JsonNode desired =
                jdbc.query("SELECT desired FROM sdui_rgb_sync_effect WHERE user_id=? AND device_id=? AND NOT stopped",
                            (rs, n) -> json.json(rs.getString(1)), user, device)
                        .stream()
                        .findFirst()
                        .orElse(null);
        if (desired == null)
            return;
        if (desired.hasNonNull("stop_at_utc_ms")
                && desired.path("stop_at_utc_ms").asLong() <= System.currentTimeMillis())
            return;
        JsonNode clock = time.status(device);
        if (!Set.of("synced", "holdover").contains(clock.path("state").asText())
                || clock.path("uncertainty_ms").asDouble(1e9) > 50)
            return;
        JsonNode actual = apply(device, "feedback.rgb.sync.status", null);
        if (desired.path("effect_id").asText().equals(actual.path("effect_id").asText())
                && desired.path("revision").asLong() == actual.path("revision").asLong()
                && Set.of("running", "scheduled", "complete").contains(actual.path("state").asText()))
            return;
        // Recheck cancellation/revision after the network status round trip.
        Integer current = jdbc.queryForObject("SELECT count(*) FROM sdui_rgb_sync_effect WHERE user_id=? AND "
                                              + "device_id=? AND NOT stopped AND desired=?::jsonb",
                Integer.class, user, device, desired.toString());
        if (current != null && current == 1)
            apply(device, "feedback.rgb.sync.set", desired);
    }
    @PreDestroy
    public void close() {
        worker.shutdownNow();
    }
}
