package com.zwbd.agentnexus.sdui.v2.local;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.device.contract.OwnedDeviceQuery;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.resource.SdEventAwaiter;
import com.zwbd.agentnexus.sdui.v2.session.*;
import com.zwbd.agentnexus.sdui.v2.transport.*;
import jakarta.annotation.PreDestroy;
import java.util.*;
import java.util.concurrent.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/** Timestamped probe exchange; network callbacks never wait for a round trip. */
@Service
@RequiredArgsConstructor
@Slf4j
public class DeviceTimeService implements V2Contexts.EventSink {
    private final PlatformRequestService requests;
    private final SdEventAwaiter awaiter;
    private final SdCommandService commands;
    private final DeviceConnectionRegistry connections;
    private final CapabilityRegistryV2 capabilities;
    private final DeviceTenantScope tenants;
    private final OwnedDeviceQuery devices;
    private final org.springframework.context.ApplicationEventPublisher events;
    public record ClockDiscontinuity() {}
    @Value("${sdui.time.platform-clock-error-ms:-1}") private long clockErrorMs;
    record Sample(String sync, String boot, long anchor, long utc, double uncertainty, double rtt) {}
    private static final class Probe {
        final long generation;
        final CompletableFuture<V2Contexts.EventContext> response = new CompletableFuture<>();
        volatile long sentUtc, sentNanos;
        Probe(long generation) {
            this.generation = generation;
        }
    }
    private final Map<String, Probe> probes = new ConcurrentHashMap<>();
    private final Map<String, Long> due = new ConcurrentHashMap<>();
    private final Set<String> running = ConcurrentHashMap.newKeySet();
    private final ExecutorService workers =
            new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(64), r -> {
                var t = new Thread(r, "device-time");
                t.setDaemon(true);
                return t;
            }, new ThreadPoolExecutor.AbortPolicy());
    @Override
    public List<String> names() {
        return List.of("time.sample", "time.status");
    }
    @Override
    public void onEvent(V2Contexts.EventContext e) {
        if (e.body()==null||!e.body().isObject()||!connections.isCurrent(e.deviceId(), e.generation()))
            return;
        if ("time.status".equals(e.name())) {
            awaiter.onEvent(e);
            return;
        }
        Probe probe = probes.get(e.deviceId() + ":" + e.body().path("sync_id").asText());
        if (probe != null && probe.generation == e.generation())
            probe.response.complete(e);
    }
    public JsonNode status(String device) {
        owned(device);
        var result = commands.execute(device, "time.status.get", null, "time.status", null, 10000).join();
        if (!result.completed())
            throw new IllegalStateException(result.error());
        return result.event();
    }
    public void synchronize(String device) {
        owned(device);
        if(clockErrorMs<0||clockErrorMs>998)throw new IllegalStateException("platform_clock_error_ms_not_configured");
        submit(device);
    }
    private void owned(String device) {
        if (devices.findOwned(device).isEmpty())
            throw new IllegalArgumentException("device_not_found");
    }
    @EventListener
    public void ready(DeviceRuntimeReadyEvent e) {
        if (capabilities.schemaFor(e.deviceId()).map(s -> s.action("time.probe") != null).orElse(false)) {
            due.put(e.deviceId(), 0L);
            submit(e.deviceId());
        }
    }
    @EventListener
    public void disconnected(DeviceDisconnectedEvent e) {
        forget(e.deviceId());
    }
    @EventListener
    public void takenOver(DeviceConnectionTakenOverEvent e) {
        forget(e.deviceId());
    }
    private void forget(String device) {
        due.remove(device);
        probes.forEach((k, v) -> {
            if (k.startsWith(device + ":"))
                v.response.completeExceptionally(new IllegalStateException("connection_changed"));
        });
    }
    @Scheduled(fixedDelay = 1000)
    public void tick() {
        long now = System.nanoTime();
        due.forEach((device, when) -> {
            if (now >= when && connections.isOnline(device))
                submit(device);
        });
    }
    private void submit(String device) {
        if (!running.add(device))
            return;
        try {
            workers.execute(() -> {
                boolean ok = false;
                try {
                    ok = tenants.callWith(device, () -> exchange(device));
                } catch (RuntimeException e) {
                    log.debug("Device time synchronization deferred: device={}, reason={}", device, e.getMessage());
                } finally {
                    if (connections.isOnline(device))
                        due.put(device, System.nanoTime() + TimeUnit.SECONDS.toNanos(ok ? 300 : 30));
                    running.remove(device);
                }
            });
        } catch (RejectedExecutionException e) {
            running.remove(device);
        }
    }
    private boolean exchange(String device) {
        if (clockErrorMs < 0 || clockErrorMs > 998)
            return false;
        long gen = connections.currentGeneration(device);
        String user = tenants.ownerOf(device);
        Sample best = null;
        String boot = null;
        for (int n = 0; n < 3; n++) {
            if (!connections.isCurrent(device, gen) || !Objects.equals(user, tenants.ownerOf(device)))
                return false;
            String sync = UUID.randomUUID().toString();
            Probe p = new Probe(gen);
            String key = device + ":" + sync;
            probes.put(key, p);
            try {
                var request = requests.prepare(device, "time.probe", Map.of("sync_id", sync), 2000);
                if (request.connectionGeneration() != gen)
                    return false;
                request.dispatch(() -> {
                    p.sentUtc = System.currentTimeMillis();
                    p.sentNanos = System.nanoTime();
                });
                var outcome = request.result().join();
                if (!outcome.ok())
                    continue;
                var response = p.response.get(2, TimeUnit.SECONDS);
                JsonNode body = response.body();
                String responseBoot = body.path("boot_id").asText();
                if (!responseBoot.matches("[0-9a-f]{32}"))
                    continue;
                if (boot != null && !boot.equals(responseBoot))
                    return false;
                boot = responseBoot;
                double elapsed=(response.receivedNanos()-p.sentNanos)/1_000_000.0;
                if(Math.abs((response.receivedUtcMs()-p.sentUtc)-elapsed)>50){events.publishEvent(new ClockDiscontinuity());return false;}
                Sample sample = calculate(sync, boot, p.sentUtc, p.sentNanos, response.receivedUtcMs(),
                        response.receivedNanos(),
                        LocalRecordingService.integer(body, "device_receive_ms", 0, 9_007_199_254_740_991L),
                        LocalRecordingService.integer(body, "device_send_ms", 0, 9_007_199_254_740_991L), clockErrorMs);
                if (best == null || sample.rtt < best.rtt)
                    best = sample;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            } catch (ExecutionException | TimeoutException | RuntimeException e) {
                log.debug("Discarded device time sample: device={}", device);
            } finally {
                probes.remove(key, p);
            }
            if (n < 2)
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
        }
        if (best == null || !connections.isCurrent(device, gen))
            return false;
        var result = commands.execute(device, "time.adjust",
                                     Map.of("sync_id", best.sync, "boot_id", best.boot, "device_anchor_ms", best.anchor,
                                             "utc_anchor_ms", best.utc, "uncertainty_ms", best.uncertainty),
                                     "time.status", null, 2000, gen)
                             .join();
        return result.completed() && "synced".equals(result.event().path("state").asText());
    }
    static Sample calculate(
            String sync, String boot, long p1, long m1, long p4, long m4, long d2, long d3, long clockError) {
        double elapsed = (m4 - m1) / 1_000_000.0, rtt = elapsed - (d3 - d2);
        if (d3 < d2 || rtt < 0 || rtt > 500 || Math.abs((p4 - p1) - elapsed) > 50 || clockError < 0)
            throw new IllegalArgumentException("invalid_time_sample");
        return new Sample(
                sync, boot, d3, Math.round((p1 + (double) p4 + d3 - d2) / 2), Math.ceil(rtt / 2) + clockError + 2, rtt);
    }
    @PreDestroy
    public void close() {
        workers.shutdownNow();
    }
}
