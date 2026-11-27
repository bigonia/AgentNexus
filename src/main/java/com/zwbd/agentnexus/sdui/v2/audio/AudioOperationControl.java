package com.zwbd.agentnexus.sdui.v2.audio;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;

/** Cooperative interruption lets a debug replacement release a device lane occupied by audio. */
@Component
public class AudioOperationControl {
    private final ConcurrentHashMap<String, Object> locks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Object> versions = new ConcurrentHashMap<>();

    public Object version(String deviceId) {
        return versions.computeIfAbsent(deviceId, ignored -> new Object());
    }

    public void interrupt(String deviceId) {
        synchronized (lock(deviceId)) { versions.put(deviceId, new Object()); }
    }

    private Object lock(String deviceId) { return locks.computeIfAbsent(deviceId, ignored -> new Object()); }

    public boolean sendIfCurrent(String deviceId, Object version, java.util.function.BooleanSupplier send) {
        synchronized (lock(deviceId)) { return current(deviceId, version) && send.getAsBoolean(); }
    }

    public boolean current(String deviceId, Object version) {
        return version == null || versions.get(deviceId) == version;
    }
}
