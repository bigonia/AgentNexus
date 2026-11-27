package com.zwbd.agentnexus.sdui.workflow;

import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Tracks the latest workflow page only; it does not reserve device resources. */
@Component
public class InteractionDeviceGuard {
    private final Map<String, String> owners = new ConcurrentHashMap<>();
    private final ThreadLocal<String> executing = new ThreadLocal<>();
    private final Map<String, Map<String, Object>> updates = new ConcurrentHashMap<>();

    public boolean claim(String device, String owner) {
        owners.put(device, owner);
        return true;
    }

    public void release(String device, String owner) { owners.remove(device, owner); }
    public boolean held(String device) { return owners.containsKey(device); }
    public <T> T as(String owner, Supplier<T> task) {
        String previous = executing.get();
        executing.set(owner);
        try { return task.get(); }
        finally { if (previous == null) executing.remove(); else executing.set(previous); }
    }



    public Map<String, Object> takeUpdate(String device) { return updates.remove(device); }

    public void rememberSection(String device, Object section, String scene) {
        var update = new java.util.LinkedHashMap<String, Object>();
        update.put("section", section); update.put("scene_id", scene);
        updates.put(device, update);
    }
}
