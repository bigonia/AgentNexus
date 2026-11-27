package com.zwbd.agentnexus.sdui.v2.transport;

import com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Platform command ownership only; this is not a snapshot of terminal light state. */
@Component
public class RgbCommandControl {
    public record Captured<T>(T result, String token) { }
    private final Map<String, String> owners = new ConcurrentHashMap<>();
    private final Object[] locks = new Object[64];
    private final ThreadLocal<String[]> capture = new ThreadLocal<>();

    public RgbCommandControl() {
        java.util.Arrays.setAll(locks, i -> new Object());
    }

    private Object lock(String device) { return locks[Math.floorMod(device.hashCode(), locks.length)]; }

    /** Fence even an uncertain send: an older cleanup must never overwrite a newer request. */
    public boolean send(String device, Supplier<Boolean> sender) {
        synchronized (lock(device)) {
            String token = UUID.randomUUID().toString();
            owners.put(device, token);
            if (capture.get() != null) capture.get()[0] = token;
            return sender.get();
        }
    }

    public <T> Captured<T> capture(Supplier<T> action) {
        String[] previous = capture.get();
        String[] current = new String[1];
        capture.set(current);
        try { return new Captured<>(action.get(), current[0]); }
        finally { if (previous == null) capture.remove(); else capture.set(previous); }
    }

    public <T> T ifCurrent(String device, String token, Supplier<T> action, Supplier<T> skipped) {
        synchronized (lock(device)) {
            return token != null && token.equals(owners.get(device)) ? action.get() : skipped.get();
        }
    }

    @EventListener
    public void disconnected(DeviceDisconnectedEvent event) { forget(event.deviceId()); }

    @EventListener
    public void takenOver(DeviceConnectionTakenOverEvent event) { forget(event.deviceId()); }

    private void forget(String device) {
        synchronized (lock(device)) { owners.remove(device); }
    }
}
