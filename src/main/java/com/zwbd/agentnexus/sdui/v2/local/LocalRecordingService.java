package com.zwbd.agentnexus.sdui.v2.local;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.resource.device.SdOperationQueue;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import com.zwbd.agentnexus.sdui.v2.transport.V2Contexts;
import jakarta.annotation.PreDestroy;
import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class LocalRecordingService {
    private final LocalRecordingStore store;
    private final OwnedDeviceQuery devices;
    private final DeviceTenantScope tenants;
    private final DeviceConnectionRegistry connections;
    private final CapabilityRegistryV2 capabilities;
    private final SdCommandService commands;
    private final PlatformRequestService requests;
    private final ResourceReadBinarySink blocks;
    private final SdOperationQueue sdQueue;
    private final ObjectMapper mapper;
    private final com.zwbd.agentnexus.sdui.app.artifact.AppArtifactService artifacts;
    @Value("${sdui.audio.local-recording-directory:./upload-dir/local-recordings}") private String directory;
    private final Set<String> observedDevices = ConcurrentHashMap.newKeySet();
    private final Set<String> active = ConcurrentHashMap.newKeySet();
    private final ExecutorService workers =
            new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(32), r -> {
                var t = new Thread(r, "local-recording");
                t.setDaemon(true);
                return t;
            }, new ThreadPoolExecutor.AbortPolicy());

    public static String recordingId(String id) {
        if (id == null || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
            throw new IllegalArgumentException("invalid_recording_id");
        return id;
    }
    private String user(String device) {
        if (devices.findOwned(device).isEmpty())
            throw new IllegalArgumentException("device_not_found");
        return GlobalContext.getUserId();
    }
    private boolean supported(String device) {
        return capabilities.rawSchemaFor(device,com.zwbd.agentnexus.sdui.v2.capability.SchemaKind.COMMAND)
                .map(schema->schema.json().path("local_recording").path("supported").asBoolean(false)).orElse(false);
    }
    private void current(String user, String device, long generation) {
        if (!user.equals(tenants.ownerOf(device)))
            throw new IllegalStateException("device_ownership_changed");
        if (!connections.isCurrent(device, generation))
            throw new IllegalStateException("connection_changed");
    }
    public List<LocalRecordingStore.Recording> list(String device, String after, int limit) {
        if (limit < 1 || limit > 100)
            throw new IllegalArgumentException("invalid_limit");
        if (!after.isEmpty())
            recordingId(after);
        return store.list(user(device), device, after, limit);
    }
    public LocalRecordingStore.Recording get(String device, String id) {
        return store.get(user(device), device, recordingId(id));
    }
    public Map<String, Object> start(String device, String id, String context) {
        String user = user(device);
        recordingId(id);
        if (context == null)
            context = "";
        if (context.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 256)
            throw new IllegalArgumentException("context_too_long");
        if (!supported(device))
            throw new IllegalStateException("unsupported");
        // An explicitly platform-created fresh identity is allowed after reassignment;
        // identities known to a previous owner are never adopted.
        if (store.knownToOtherOwner(user, device, id))
            throw new IllegalArgumentException("recording_not_found");
        var initial = mapper.createObjectNode()
                              .put("recording_id", id)
                              .put("context", context)
                              .put("mode", "local")
                              .put("state", "starting");
        store.create(user, device, id, initial);
        var old = store.get(user, device, id).snapshot();
        if (!context.equals(old.path("context").asText()))
            throw new IllegalStateException("recording_conflict");
        var outcome = requests.send(device, "audio.capture.start",
                                      Map.of("mode", "local", "recording_id", id, "context", context))
                              .join();
        return Map.of(
                "recordingId", id, "accepted", outcome.ok(), "error", outcome.error() == null ? "" : outcome.error());
    }
    public JsonNode refresh(String device, String id) {
        String user = user(device);
        recordingId(id);
        store.get(user, device, id);
        long generation = connections.currentGeneration(device);
        JsonNode snapshot = command(
                device, generation, "audio.recording.status", Map.of("recording_id", id), "audio.recording.state");
        observe(user, device, snapshot);
        return snapshot;
    }
    public Map<String, Object> stop(String device, String id) {
        String owner = user(device);
        recordingId(id);
        store.get(owner, device, id);
        var result = requests.send(device, "audio.capture.stop", Map.of("mode", "local", "recording_id", id)).join();
        return Map.of("accepted", result.ok(), "error", result.error() == null ? "" : result.error());
    }
    public void remove(String device, String id) {
        String user = user(device);
        recordingId(id);
        var record=store.get(user,device,id);
        if(Set.of("queued","receiving").contains(record.downloadState()))throw new IllegalStateException("download_busy");
        sdQueue.submit(device, () -> {
                   String lease = UUID.randomUUID().toString();
                   if (!store.lease(device, lease))
                       return CompletableFuture.failedFuture(new IllegalStateException("download_busy"));
                   try {
                       current(user, device, connections.currentGeneration(device));
                       command(device, connections.currentGeneration(device), "audio.recording.remove",
                               Map.of("recording_id", id), "audio.recording.removed");
                       // Keep the platform archive and the last observed terminal snapshot.
                       store.state(user, device, id, "source_removed", null);
                       return CompletableFuture.completedFuture(true);
                   } finally {
                       store.release(device, lease);
                   }
               }).join();
    }
    public LocalRecordingStore.Recording download(String device, String id) {
        String user = user(device);
        recordingId(id);
        var recording = store.get(user, device, id);
        if ("complete".equals(recording.downloadState()) || ("source_removed".equals(recording.downloadState()) && Files.isRegularFile(root(recording).resolve("recording.wav"))))
            return recording;
        store.state(user, device, id, "queued", null);
        schedule(user, device, id);
        return store.get(user, device, id);
    }
    public Map<String, Object> archive(String device, String id) {
        String user = user(device);
        Path file = audio(device, id);
        var saved = artifacts.uploadFile(user, "audio", "audio/wav", file);
        String artifactId = String.valueOf(saved.get("artifactId"));
        artifacts.retain(user, artifactId, "local-recording:" + get(device, id).fileId());
        return Map.of("audio", Map.of("type", "audio", "artifactId", artifactId), "recordingId", id, "partial",
                !"ready".equals(get(device, id).snapshot().path("state").asText()));
    }
    public Path audio(String device, String id) {
        var record = get(device, id);
        if (!"complete".equals(record.downloadState()) && !"source_removed".equals(record.downloadState()))
            throw new IllegalStateException("download_not_complete");
        Path file = root(record).resolve("recording.wav");
        if (!Files.isRegularFile(file))
            throw new IllegalStateException("archive_missing");
        return file;
    }
    public void observe(V2Contexts.EventContext event) {
        if (connections.isCurrent(event.deviceId(), event.generation()))
            observe(tenants.ownerOf(event.deviceId()), event.deviceId(), event.body());
    }
    private void observe(String user, String device, JsonNode s) {
        if (user == null || s == null || !s.isObject())
            return;
        recordingId(s.path("recording_id").asText());
        if (!store.mayImport(user, device, s.path("recording_id").asText()))
            return;
        integer(s, "revision", 1, 9_007_199_254_740_991L);
        if (!Set.of("recording", "finalizing", "ready", "partial", "failed").contains(s.path("state").asText())
                || !"local".equals(s.path("mode").asText()))
            throw new IllegalArgumentException("invalid_recording_state");
        var snapshot = s.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) snapshot).remove("request_id");
        store.observe(user, device, snapshot);
    }
    public void captureEvent(V2Contexts.EventContext event) {
        // Notifications are hints; only revisioned snapshots can mutate durable terminal state.
        if (!connections.isCurrent(event.deviceId(), event.generation()))
            return;
        String id = event.body().path("recording_id").asText();
        recordingId(id);
        enqueue(() -> tenants.runWith(event.deviceId(), () -> {
            try {
                String owner = tenants.ownerOf(event.deviceId());
                if (owner == null || !store.mayImport(owner, event.deviceId(), id))
                    return;
                long generation = connections.currentGeneration(event.deviceId());
                JsonNode snapshot = command(event.deviceId(), generation, "audio.recording.status",
                        Map.of("recording_id", id), "audio.recording.state");
                observe(owner, event.deviceId(), snapshot);
            } catch (RuntimeException e) {
                log.debug("Local capture refresh deferred: device={}", event.deviceId());
            }
        }));
    }
    @EventListener
    public void ready(DeviceRuntimeReadyEvent event) {
        if (supported(event.deviceId())) {
            observedDevices.add(event.deviceId());
            enqueue(() -> reconcile(event.deviceId()));
        }
    }
    @Scheduled(fixedDelay = 30000)
    public void recover() {
        for (String[] job : store.pending())
            if (connections.isOnline(job[1]) && job[0].equals(tenants.ownerOf(job[1])))
                schedule(job[0], job[1], job[2]);
        // Repeated full scans account for insertions before the non-snapshot cursor.
        for (String device : observedDevices)
            if (supported(device))
                enqueue(() -> reconcile(device));
    }
    public void reconcileAsync(String device) {
        user(device);
        enqueue(() -> reconcile(device));
    }
    private void reconcile(String device) {
        try {
            tenants.runWith(device, () -> {
                String owner = tenants.ownerOf(device);
                long gen = connections.currentGeneration(device);
                String after = null;
                for (int page = 0; page < 32; page++) {
                    current(owner, device, gen);
                    Map<String, Object> body = new HashMap<>();
                    body.put("after_id", after);
                    body.put("limit", 8);
                    JsonNode result = command(device, gen, "audio.recording.list", body, "audio.recording.list");
                    JsonNode items = result.path("items");
                    if (!items.isArray() || items.size() > 8)
                        throw new IllegalStateException("invalid_recording_page");
                    String previous = after;
                    for (JsonNode item : items) {
                        String id = recordingId(item.path("recording_id").asText());
                        if (previous != null && id.compareTo(previous) <= 0)
                            throw new IllegalStateException("invalid_recording_cursor");
                        observe(owner, device, item);
                        previous = id;
                    }
                    if (result.path("next_after_id").isNull())
                        break;
                    String next = recordingId(result.path("next_after_id").asText());
                    if (items.isEmpty() || !next.equals(previous))
                        throw new IllegalStateException("invalid_recording_cursor");
                    after = next;
                }
            });
        } catch (RuntimeException e) {
            log.warn("Local recording reconciliation failed: device={}, reason={}", device, e.getMessage());
        }
    }
    private void schedule(String user, String device, String id) {
        String key = user + ":" + device + ":" + id;
        if (!active.add(key))
            return;
        try {
            workers.execute(() -> {
                try {
                    sdQueue.submit(device, () -> {
                               try {
                                   tenants.runWith(device, () -> receive(user, device, id));
                                   return CompletableFuture.completedFuture(true);
                               } catch (RuntimeException e) {
                                   return CompletableFuture.failedFuture(e);
                               }
                           }).join();
                } catch (RuntimeException e) {
                    String reason = error(e);
                    store.state(user, device, id,
                            Set.of("connection_changed", "not_connected", "device_busy", "lease_lost").contains(reason)
                                    ? "queued"
                                    : "failed",
                            reason);
                } finally {
                    active.remove(key);
                }
            });
        } catch (RejectedExecutionException e) {
            active.remove(key);
        }
    }
    private void enqueue(Runnable work) {
        try {
            workers.execute(work);
        } catch (RejectedExecutionException e) {
            log.debug("Local recording queue full; reconciliation will retry");
        }
    }
    private Path root(LocalRecordingStore.Recording recording) {
        Path root = Path.of(directory).toAbsolutePath().normalize();
        return root.resolve(UUID.fromString(recording.fileId()).toString());
    }
    private void receive(String user, String device, String id) {
        String lease = UUID.randomUUID().toString();
        if (!store.lease(device, lease))
            throw new IllegalStateException("device_busy");
        try {
            long gen = connections.currentGeneration(device);
            current(user, device, gen);
            JsonNode snapshot =
                    command(device, gen, "audio.recording.status", Map.of("recording_id", id), "audio.recording.state");
            observe(user, device, snapshot);
            if (!Set.of("ready", "partial").contains(snapshot.path("state").asText()))
                throw new IllegalStateException("recording_not_ready");
            int count = (int) integer(snapshot, "segment_count", 1, 4096);
            long expectedSample = 0;
            for (int from = 0; from < count;) {
                current(user, device, gen);
                renew(device, lease);
                JsonNode page = command(device, gen, "audio.recording.segments",
                        Map.of("recording_id", id, "from", from, "limit", 8), "audio.recording.segments");
                if (!id.equals(page.path("recording_id").asText())
                        || page.path("revision").asLong() != snapshot.path("revision").asLong())
                    throw new IllegalStateException("recording_changed");
                JsonNode items = page.path("items");
                if (!items.isArray() || items.isEmpty() || items.size() > 8)
                    throw new IllegalStateException("invalid_segments");
                for (JsonNode item : items) {
                    if (from >= count || integer(item, "index", 0, 4095) != from
                            || integer(item, "sample_offset", 0, Long.MAX_VALUE) != expectedSample)
                        throw new IllegalStateException("segment_gap");
                    String hash = item.path("sha256").asText();
                    if (!hash.matches("[0-9a-f]{64}") || !"pcm_s16le".equals(item.path("type").asText()))
                        throw new IllegalStateException("invalid_segment");
                    long samples = integer(item, "sample_count", 1, 2646000), size = integer(item, "size", 66, 8388608);
                    if (size != 64 + 2 * samples || (from < count - 1 && samples != 2646000))
                        throw new IllegalStateException("invalid_segment_size");
                    store.segment(user, device, id,
                            new LocalRecordingStore.Segment(from, hash, size, expectedSample, samples, 0, false));
                    from++;
                    expectedSample += samples;
                }
                if (from < count
                        && (!page.path("next_from").isIntegralNumber() || page.path("next_from").asInt() != from))
                    throw new IllegalStateException("invalid_segment_cursor");
            }
            if (integer(snapshot, "sample_count", 1, Long.MAX_VALUE) != expectedSample
                    || integer(snapshot, "audio_bytes", 2, Long.MAX_VALUE) != expectedSample * 2)
                throw new IllegalStateException("sample_count_mismatch");
            var recording = store.get(user, device, id);
            Path folder = root(recording);
            Files.createDirectories(folder);
            store.state(user, device, id, "receiving", null);
            List<LocalRecordingStore.Segment> segments = store.segments(user, device, id).stream().filter(segment->segment.index()<count).toList();
            if (segments.size() != count)
                throw new IllegalStateException("segment_count_changed");
            for (var segment : segments) receiveSegment(user, device, id, gen, folder, segment, lease);
            current(user, device, gen);
            renew(device, lease);
            assemble(folder, segments, expectedSample);
            store.state(user, device, id, "complete", null);
        } catch (IOException e) {
            throw new IllegalStateException("local_storage_failed", e);
        } finally {
            store.release(device, lease);
        }
    }
    private void receiveSegment(String user, String device, String id, long gen, Path folder,
            LocalRecordingStore.Segment s, String lease) throws IOException {
        Path file = folder.resolve(s.index() + ".sdr");
        long offset = Files.exists(file) ? Math.min(Files.size(file), s.durable()) : 0;
        boolean verified = s.verified() && offset == s.size();
        try {
            if (verified)
                verify(file, s);
        } catch (RuntimeException e) {
            verified = false;
            offset = 0;
        }
        if (!verified && s.verified())
            offset = 0;
        String transfer = UUID.randomUUID().toString().replace("-", "");
        try (RandomAccessFile out = new RandomAccessFile(file.toFile(), "rw");
                java.nio.channels.FileLock lock = out.getChannel().tryLock()) {
            if (lock == null)
                throw new IllegalStateException("device_busy");
            out.setLength(offset);
            store.progress(user, device, id, s.index(), offset, verified);
            checkState(command(device, gen, "resource.read.begin",
                               Map.of("recording_id", id, "index", s.index(), "sha256", s.hash(), "transfer_id",
                                       transfer, "offset", offset),
                               "resource.read.state"),
                    transfer, offset, "reading");
            while (offset < s.size()) {
                current(user, device, gen);
                renew(device, lease);
                int length = (int) Math.min(4096, s.size() - offset);
                byte[] bytes = null;
                for (int attempt = 0; attempt < 3; attempt++) {
                    CompletableFuture<byte[]> data = blocks.await(device, gen, transfer, offset, length);
                    try {
                        var prepared = requests.prepare(device, "resource.read.chunk",
                                Map.of("transfer_id", transfer, "offset", offset, "length", length), 10000);
                        if (prepared.connectionGeneration() != gen)
                            throw new IllegalStateException("connection_changed");
                        prepared.dispatch();
                        var result = prepared.result().join();
                        if (!result.ok())
                            throw new IllegalStateException(result.error());
                        bytes = data.join();
                        break;
                    } catch (RuntimeException e) {
                        if (attempt == 2)
                            throw e;
                    } finally {
                        data.cancel(false);
                    }
                }
                current(user, device, gen);
                renew(device, lease);
                out.seek(offset);
                out.write(bytes);
                out.getFD().sync();
                offset += length;
                store.progress(user, device, id, s.index(), offset, false);
                checkState(command(device, gen, "resource.read.ack",
                                   Map.of("transfer_id", transfer, "safe_offset", offset), "resource.read.state"),
                        transfer, offset, "reading");
            }
            verify(file, s);
            store.progress(user, device, id, s.index(), s.size(), true);
            checkState(command(device, gen, "resource.read.commit",
                               Map.of("transfer_id", transfer, "sha256", s.hash(), "size", s.size()),
                               "resource.read.state"),
                    transfer, s.size(), "complete");
        } catch (IllegalStateException e) {
            if ("hash_mismatch".equals(e.getMessage()) || "invalid_resource".equals(e.getMessage())) {
                store.progress(user, device, id, s.index(), 0, false);
                Files.deleteIfExists(file);
            }
            throw e;
        } finally {
            if (connections.isCurrent(device, gen))
                requests.send(device, "resource.read.abort", Map.of("transfer_id", transfer));
        }
    }
    private static void checkState(JsonNode state, String transfer, long offset, String expected) {
        if (!transfer.equals(state.path("transfer_id").asText()) || !expected.equals(state.path("state").asText())
                || !state.path("safe_offset").isIntegralNumber() || state.path("safe_offset").asLong() != offset)
            throw new IllegalStateException("invalid_read_state");
    }
    private void renew(String device, String lease) {
        if (!store.renew(device, lease))
            throw new IllegalStateException("lease_lost");
    }
    private JsonNode command(String device, long gen, String name, Object body, String event) {
        var result = commands.execute(device, name, body, event, null, 10000, gen).join();
        if (!result.completed())
            throw new IllegalStateException(result.error() == null ? "missing_event" : result.error());
        return result.event();
    }
    static void verify(Path file, LocalRecordingStore.Segment s) throws IOException {
        if (Files.size(file) != s.size())
            throw new IllegalStateException("invalid_resource");
        byte[] header;
        try (InputStream in = Files.newInputStream(file)) {
            header = in.readNBytes(64);
        }
        var h = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
        if (header.length != 64 || h.getInt(0) != 0x31524453 || h.get(4) != 1 || h.get(5) != 2
                || Short.toUnsignedInt(h.getShort(6)) != 64 || Integer.toUnsignedLong(h.getInt(8)) != s.size() - 64
                || h.getInt(20) != 22050 || h.get(24) != 1)
            throw new IllegalStateException("invalid_resource");
        for (int i = 12; i < 64; i++)
            if ((i < 20 || i > 24) && header[i] != 0)
                throw new IllegalStateException("invalid_resource");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            try (InputStream in = Files.newInputStream(file)) {
                int n;
                while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n);
            }
            if (!s.hash().equals(HexFormat.of().formatHex(digest.digest())))
                throw new IllegalStateException("hash_mismatch");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
    private void assemble(Path folder, List<LocalRecordingStore.Segment> segments, long samples) throws IOException {
        long bytes = samples * 2;
        boolean rf64 = bytes > 0xffff_ffffL - 36;
        Path temporary = folder.resolve("recording.wav.tmp"), target = folder.resolve("recording.wav");
        try (FileOutputStream stream = new FileOutputStream(temporary.toFile())) {
            var header = ByteBuffer.allocate(rf64 ? 80 : 44).order(ByteOrder.LITTLE_ENDIAN);
            header.putInt(rf64 ? 0x34364652 : 0x46464952).putInt(rf64 ? -1 : (int) (bytes + 36)).putInt(0x45564157);
            if (rf64)
                header.putInt(0x34367364).putInt(28).putLong(bytes + 72).putLong(bytes).putLong(samples).putInt(0);
            header.putInt(0x20746d66)
                    .putInt(16)
                    .putShort((short) 1)
                    .putShort((short) 1)
                    .putInt(22050)
                    .putInt(44100)
                    .putShort((short) 2)
                    .putShort((short) 16)
                    .putInt(0x61746164)
                    .putInt(rf64 ? -1 : (int) bytes);
            stream.write(header.array());
            byte[] buffer = new byte[8192];
            for (var s : segments) {
                verify(folder.resolve(s.index() + ".sdr"), s);
                try (InputStream in = Files.newInputStream(folder.resolve(s.index() + ".sdr"))) {
                    in.skipNBytes(64);
                    int n;
                    while ((n = in.read(buffer)) != -1) stream.write(buffer, 0, n);
                }
            }
            stream.getFD().sync();
        }
        Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        try (FileChannel folderChannel = FileChannel.open(folder, StandardOpenOption.READ)) {
            folderChannel.force(true);
        }
    }
    static long integer(JsonNode object, String key, long min, long max) {
        JsonNode v = object.get(key);
        if (v == null || !v.isIntegralNumber() || !v.canConvertToLong() || v.longValue() < min || v.longValue() > max)
            throw new IllegalArgumentException("invalid_" + key);
        return v.longValue();
    }
    private static String error(Throwable e) {
        while (e.getCause() != null) e = e.getCause();
        String value = e.getMessage();
        return value == null ? "download_failed" : value.substring(0, Math.min(128, value.length()));
    }
    @PreDestroy
    public void close() {
        workers.shutdownNow();
    }
}
