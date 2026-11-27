package com.zwbd.agentnexus.sdui.scene;

import com.zwbd.agentnexus.sdui.v2.business.*;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Platform scenes are distinct from the generated terminal navigation rule groups. */
@Component
@RequiredArgsConstructor
public class TerminalSceneRegistry {
    public static final String HOME = "home";
    public static final String HOME_RULE = "nexus-home";

    public static final class Foreground {
        public volatile String scene;
        public volatile String ruleId;
        public volatile String mode = "manual";
        public volatile Map<String, String> routes = Map.of();
        public volatile Map<String, Object> section;
        public volatile boolean confirmed;
        public volatile String error;
    }

    private final TerminalSceneStore store;
    private final CapabilityQueryService capabilities;
    private final Map<String, java.util.concurrent.atomic.AtomicLong> viewRevisions = new ConcurrentHashMap<>();
    public long viewRevision(String device) {
        var revision = viewRevisions.get(device);
        return revision == null ? 0 : revision.get();
    }
    private final Map<String, Foreground> foregrounds = new ConcurrentHashMap<>();
    private final Map<String, Map<String, String>> ruleOwners = new ConcurrentHashMap<>();
    private final ThreadLocal<String> switching = new ThreadLocal<>();
    private final ThreadLocal<TerminalSceneStore.Settings> candidate = new ThreadLocal<>();

    public TerminalSceneStore.Settings settings(String deviceId) {
        return deviceId.equals(switching.get()) && candidate.get() != null ? candidate.get() : store.settings(deviceId);
    }
    public <T> T candidate(String deviceId, TerminalSceneStore.Settings settings, Supplier<T> action) {
        candidate.set(settings);
        try { return switching(deviceId, action); }
        finally { candidate.remove(); }
    }

    public Foreground foreground(String deviceId) { return foregrounds.get(deviceId); }
    public void foreground(String deviceId, Foreground value) {
        if (value == null) foregrounds.remove(deviceId); else foregrounds.put(deviceId, value);
    }
    public Set<String> activeDevices() {
        Set<String> devices = new HashSet<>(foregrounds.keySet());

        return Set.copyOf(devices);
    }
    public void forget(String deviceId) {
        foregrounds.remove(deviceId); ruleOwners.remove(deviceId);
    }
    public void commitOwners(String deviceId, Map<String, BusinessConfigService.ActiveBusinessState> deployments) {
        Map<String, String> owners = new HashMap<>();
        deployments.forEach((id, state) -> state.config().scenes().forEach(scene -> owners.put(scene.id(), id)));
        ruleOwners.put(deviceId, Map.copyOf(owners));
    }
    public boolean enabled(String deviceId) { return settings(deviceId).enabled(); }

    public <T> T switching(String deviceId, Supplier<T> action) {
        String previous = switching.get();
        switching.set(deviceId);
        try { return action.get(); }
        finally { if (previous == null) switching.remove(); else switching.set(previous); }
    }

    public boolean allowsView(String deviceId, String ruleId) { return true; }

    public void viewAccepted(String deviceId, String ruleId) {
        viewRevisions.computeIfAbsent(deviceId, ignored -> new java.util.concurrent.atomic.AtomicLong()).incrementAndGet();
        String owner = ruleId == null ? null : ruleOwners.getOrDefault(deviceId, Map.of()).get(ruleId);
        var current = foreground(deviceId);
        if (owner != null) {
            if (current == null || !owner.equals(current.scene)) {
                current = new Foreground(); current.scene = owner; current.mode = "business";
                foreground(deviceId, current);
            }
            current.confirmed = true;
        }
        if (current != null) current.ruleId = ruleId;
    }

    public List<String> inputTriggers(String deviceId) {
        return capabilities.knownSchemaOf(deviceId).stream().flatMap(schema -> schema.triggers() == null
                        ? java.util.stream.Stream.empty() : schema.triggers().stream())
                .filter(t -> t.configurable() && t.id().startsWith("button.")
                        && (t.id().endsWith("short_press") || t.id().endsWith("long_press")))
                .map(t -> t.id()).distinct().toList();
    }

    public List<String> navigationTriggers(String deviceId) {
        Set<String> nativeKeys = capabilities.knownSchemaOf(deviceId)
                .filter(schema -> schema.surface() != null && schema.surface().ui() != null)
                .map(schema -> schema.surface().ui().menuNativeInput().keySet()).orElse(Set.of());
        return inputTriggers(deviceId).stream().filter(t -> !nativeKeys.contains(t))
                .filter(t -> !Set.of("button.pwr.short_press", "button.plus.short_press").contains(t)).toList();
    }

    /** Pure projection: validates conflicts before replacing any terminal configuration. */
    public BusinessConfig project(String deviceId, BusinessConfig source,
            Map<String, BusinessConfigService.ActiveBusinessState> deployments) {
        var settings = settings(deviceId);
        if (!settings.enabled()) return source;
        if (deployments.size() > 5) throw new IllegalArgumentException("场景主页最多支持 5 个场景");
        var schema = capabilities.knownSchemaOf(deviceId).orElseThrow(() -> new IllegalArgumentException("设备能力尚未同步"));
        if (schema.surface() == null || schema.surface().ui() == null || schema.surface().ui().sectionTypes() == null
                || !schema.surface().ui().sectionTypes().containsAll(List.of("menu_section", "text_section")))
            throw new IllegalArgumentException("场景管理要求设备支持菜单和文本页面");
        List<String> ordered = new ArrayList<>(settings.order().stream().filter(deployments::containsKey).toList());
        deployments.keySet().stream().filter(id -> !ordered.contains(id)).sorted().forEach(ordered::add);
        Collections.reverse(ordered);
        source = DeviceBusinessProjection.compose(deviceId, deployments, ordered);
        String nav = settings.navigationTrigger();
        if (nav != null && !navigationTriggers(deviceId).contains(nav)) throw new IllegalArgumentException("导航手势未声明为可配置输入或与菜单原生输入冲突");
        List<BusinessScene> scenes = new ArrayList<>();
        for (BusinessScene scene : source.scenes()) {
            if (HOME_RULE.equals(scene.id()))
                throw new IllegalArgumentException("业务规则组使用了平台导航保留标识");
            if (nav != null && scene.bindings().stream().anyMatch(b -> nav.equals(b.triggerId())))
                throw new IllegalArgumentException("业务已占用导航手势：" + nav);
            List<TriggerBinding> bindings = new ArrayList<>(scene.bindings());
            if (nav != null) bindings.add(report(nav, settings.navigationToken()));
            scenes.add(scene.withBindings(bindings));
        }
        scenes.add(new BusinessScene(HOME_RULE, nav == null ? List.of() : List.of(report(nav, settings.navigationToken()))));
        return source.withScenes(scenes);
    }

    private static TriggerBinding report(String trigger, String token) {
        return new TriggerBinding(trigger, TriggerSource.PHYSICAL, null,
                List.of(new ResponseStep(V2Names.ACTION_PLATFORM_REPORT, Map.of("token", token))));
    }
}
